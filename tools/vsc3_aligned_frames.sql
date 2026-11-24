INCLUDE PERFETTO MODULE slices.with_context;
INCLUDE PERFETTO MODULE slices.cpu_time;

CREATE OR REPLACE PERFETTO TABLE aligned_do_frame AS
SELECT s.id, s.ts, s.dur, s.utid, s.upid,
       CAST(SUBSTR(s.name, LENGTH('Choreographer#doFrame ') + 1) AS INT) AS vsync_id
FROM thread_slice s
JOIN process p ON p.upid = s.upid
JOIN thread t ON t.utid = s.utid
WHERE p.name = 'fun.abbas.replay.glidetest'
  AND t.is_main_thread
  AND s.name GLOB 'Choreographer#doFrame [0-9]*' AND s.dur > 0;

CREATE OR REPLACE PERFETTO TABLE aligned_state AS
SELECT s.utid, s.ts, IIF(s.dur < 0, trace_end() - s.ts, s.dur) AS dur, s.state
FROM thread_state s
WHERE s.utid IN (SELECT f.utid FROM aligned_do_frame f);

DROP TABLE IF EXISTS aligned_overlap;
CREATE VIRTUAL TABLE aligned_overlap USING SPAN_JOIN(
    aligned_do_frame PARTITIONED utid, aligned_state PARTITIONED utid
);

WITH schedule AS (
    SELECT o.id,
        SUM(IIF(o.state = 'Running', o.dur, 0)) AS cpu_ns,
        SUM(IIF(o.state GLOB 'R*' AND o.state != 'Running', o.dur, 0)) AS runnable_ns,
        SUM(IIF(o.state GLOB 'D*', o.dur, 0)) AS blocked_ns,
        SUM(IIF(o.state = 'S', o.dur, 0)) AS sleeping_ns
    FROM aligned_overlap o GROUP BY o.id
), expected AS (
    SELECT e.upid, e.surface_frame_token AS vsync_id, MIN(e.ts) AS ts
    FROM expected_frame_timeline_slice e
    WHERE e.layer_name GLOB '*VisualBenchmarkActivity*'
    GROUP BY e.upid, e.surface_frame_token
), phases AS (
    SELECT f.id,
           SUM(IIF(s.name = 'Record View#draw()', s.dur, NULL)) AS draw_ns,
           SUM(IIF(s.name = 'Record View#draw()', c.cpu_time, NULL)) AS draw_cpu_ns,
           SUM(IIF(s.name = 'Record View#draw()', y.millicycles, NULL)) AS draw_millicycles,
           SUM(IIF(s.name = 'animation', c.cpu_time, NULL)) AS animation_cpu_ns,
           SUM(IIF(s.name = 'animation', y.millicycles, NULL)) AS animation_millicycles,
           SUM(IIF(s.name = 'RV Scroll', c.cpu_time, NULL)) AS scroll_cpu_ns,
           SUM(IIF(s.name = 'RV Scroll', y.millicycles, NULL)) AS scroll_millicycles
    FROM aligned_do_frame f
    JOIN thread_slice s ON s.utid = f.utid AND s.ts >= f.ts AND s.ts < f.ts + f.dur
    LEFT JOIN thread_slice_cpu_time c ON c.id = s.id
    LEFT JOIN thread_slice_cpu_cycles y ON y.id = s.id
    WHERE s.name IN ('Record View#draw()', 'animation', 'RV Scroll') AND s.dur > 0
    GROUP BY f.id
)
SELECT f.id, f.vsync_id, f.ts AS start_ns, e.ts AS expected_ns, f.dur AS wall_ns,
       s.cpu_ns, s.runnable_ns, s.blocked_ns, s.sleeping_ns,
       d.draw_ns, d.draw_cpu_ns, d.draw_millicycles,
       d.animation_cpu_ns, d.animation_millicycles, d.scroll_cpu_ns, d.scroll_millicycles,
       (SELECT c.ts - c.clock_value FROM clock_snapshot c
        WHERE c.clock_name = 'MONOTONIC' ORDER BY c.ts LIMIT 1) AS monotonic_offset_ns
FROM aligned_do_frame f
JOIN schedule s ON s.id = f.id
LEFT JOIN expected e ON e.upid = f.upid AND e.vsync_id = f.vsync_id
LEFT JOIN phases d ON d.id = f.id
ORDER BY f.ts;
