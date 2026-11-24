INCLUDE PERFETTO MODULE slices.cpu_time;
INCLUDE PERFETTO MODULE slices.with_context;

-- RV Scroll identifies the app's workload in archived APKs without trace markers.
CREATE OR REPLACE PERFETTO TABLE replay_window AS
WITH scrolling AS (
  SELECT s.upid, s.utid, MIN(s.ts) AS start, MAX(s.ts + s.dur) AS stop
  FROM thread_slice s
  WHERE s.name = 'RV Scroll' AND s.thread_name GLOB '*eplay.glidetest'
    AND s.dur > 0
  GROUP BY s.upid, s.utid
  ORDER BY COUNT(*) DESC
  LIMIT 1
), marker AS (
  SELECT s.ts AS start, s.ts + s.dur AS stop
  FROM slice s
  WHERE s.name = 'ReplayBenchmark.workload' AND s.dur > 0
  LIMIT 1
)
SELECT r.upid, r.utid, COALESCE(m.start, r.start) AS start, COALESCE(m.stop, r.stop) AS stop
FROM scrolling r LEFT JOIN marker m ON TRUE;

CREATE OR REPLACE PERFETTO TABLE replay_slices AS
SELECT s.id, s.ts, s.dur, s.utid, s.thread_name,
  CASE WHEN s.name GLOB 'Choreographer#doFrame [0-9]*' THEN 'Choreographer#doFrame'
       WHEN s.name GLOB 'RV onBindViewHolder*' THEN 'RV onBindViewHolder'
       ELSE s.name END AS name
FROM thread_slice s JOIN replay_window w ON s.upid = w.upid
WHERE s.ts >= w.start AND s.ts + s.dur <= w.stop AND s.dur > 0
  AND (s.name GLOB 'VSC3.*' OR (s.utid = w.utid AND (
    s.name IN ('RV Scroll', 'Record View#draw()', 'animation', 'traversal', 'postAndWait')
    OR s.name GLOB 'Choreographer#doFrame [0-9]*' OR s.name GLOB 'RV onBindViewHolder*'
  )));

-- These frame slices and states are each non-overlapping within the main thread.
CREATE OR REPLACE PERFETTO TABLE replay_frames AS
SELECT s.id, s.ts, s.dur FROM replay_slices s WHERE s.name = 'Choreographer#doFrame';
CREATE OR REPLACE PERFETTO TABLE replay_states AS
SELECT s.ts, IIF(s.dur = -1, trace_end() - s.ts, s.dur) AS dur, s.state
FROM thread_state s JOIN replay_window w ON w.utid = s.utid
WHERE s.ts < w.stop AND (s.dur = -1 OR s.ts + s.dur > w.start);
DROP TABLE IF EXISTS replay_frame_states;
CREATE VIRTUAL TABLE replay_frame_states USING SPAN_JOIN(replay_frames, replay_states);

CREATE OR REPLACE PERFETTO TABLE replay_thread_totals AS
SELECT t.name, COUNT(*) AS n,
  SUM(MIN(s.ts + IIF(s.dur = -1, trace_end() - s.ts, s.dur), w.stop) -
      MAX(s.ts, w.start)) / 1e6 AS cpu_ms
FROM replay_window w JOIN thread t ON t.upid = w.upid
JOIN sched s ON s.utid = t.utid
WHERE s.ts < w.stop AND (s.dur = -1 OR s.ts + s.dur > w.start)
GROUP BY t.name;

WITH waiting AS (
  SELECT j.id,
    SUM(IIF(j.state GLOB 'R*' AND j.state != 'Running', j.dur, 0)) / 1e6 AS runnable_ms,
    SUM(IIF(j.state GLOB 'D*', j.dur, 0)) / 1e6 AS blocked_ms
  FROM replay_frame_states j GROUP BY j.id
), annotated AS (
  SELECT s.name, s.dur / 1e6 AS wall_ms, c.cpu_time / 1e6 AS cpu_ms,
    f.millicycles / 1e9 AS mcycles, a.runnable_ms, a.blocked_ms
  FROM replay_slices s LEFT JOIN thread_slice_cpu_time c ON c.id = s.id
  LEFT JOIN thread_slice_cpu_cycles f ON f.id = s.id LEFT JOIN waiting a ON a.id = s.id
), frame_overlap AS (
  SELECT a.jank_type, EXISTS (
    SELECT 1 FROM replay_slices s
    WHERE s.name = 'VSC3.sample' AND s.ts <= e.ts AND e.ts < s.ts + s.dur
  ) AS during_sample
  FROM actual_frame_timeline_slice a JOIN replay_window w ON a.upid = w.upid
  JOIN expected_frame_timeline_slice e ON e.upid = a.upid AND e.surface_frame_token = a.surface_frame_token
  WHERE a.layer_name GLOB '*VisualBenchmarkActivity*' AND e.ts >= w.start AND e.ts < w.stop
    AND EXISTS (SELECT 1 FROM replay_slices s WHERE s.name = 'VSC3.sample')
)
SELECT a.name, COUNT(*) AS n,
  ROUND(SUM(a.wall_ms), 2) AS wall_sum_ms,
  ROUND(PERCENTILE(a.wall_ms, 95), 3) AS wall_p95_ms,
  ROUND(PERCENTILE(a.wall_ms, 99), 3) AS wall_p99_ms,
  ROUND(SUM(a.cpu_ms), 2) AS cpu_sum_ms,
  ROUND(PERCENTILE(a.cpu_ms, 95), 3) AS cpu_p95_ms,
  ROUND(PERCENTILE(a.cpu_ms, 99), 3) AS cpu_p99_ms,
  ROUND(PERCENTILE(a.runnable_ms, 95), 3) AS runnable_p95_ms,
  ROUND(PERCENTILE(a.blocked_ms, 95), 3) AS blocked_p95_ms,
  ROUND(1000 * SUM(a.mcycles) / SUM(IIF(a.mcycles IS NOT NULL, a.cpu_ms, NULL)), 0) AS weighted_mhz,
  COUNT(a.mcycles) AS freq_samples,
  ROUND(PERCENTILE(a.mcycles, 95), 3) AS mcycles_p95
FROM annotated a GROUP BY a.name
UNION ALL
SELECT 'thread: ' || t.name, t.n, NULL, NULL, NULL, ROUND(t.cpu_ms, 2), NULL, NULL, NULL, NULL, NULL, NULL, NULL
FROM replay_thread_totals t WHERE t.cpu_ms >= 50
UNION ALL
SELECT 'frame timeline: ' || COALESCE(a.jank_type, 'unknown'), COUNT(*),
  NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL
FROM actual_frame_timeline_slice a JOIN replay_window w ON a.upid = w.upid
WHERE a.layer_name GLOB '*VisualBenchmarkActivity*'
  AND a.ts < w.stop AND a.ts + a.dur > w.start
GROUP BY a.jank_type
UNION ALL
SELECT 'frame timeline: expected start ' || IIF(f.during_sample, 'inside', 'outside') ||
  ' VSC3.sample: ' || COALESCE(f.jank_type, 'unknown'), COUNT(*),
  NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL
FROM frame_overlap f GROUP BY f.during_sample, f.jank_type
ORDER BY name;
