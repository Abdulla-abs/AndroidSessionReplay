"""Official Perfetto trace_processor queries; schemas from Perfetto standard library.

Uses utid/upid, recorded CPU scheduling and bounded interval joins. Traces are
diagnostic runs, separate from the untraced benchmark population.
"""
import argparse,csv,io,json,os,subprocess
from pathlib import Path

p=argparse.ArgumentParser();p.add_argument('--root',type=Path,required=True)
root=p.parse_args().root
env=os.environ.copy()
# Some Windows Python launchers omit this variable; official wrapper uses it.
if os.name=='nt' and not env.get('PROCESSOR_ARCHITECTURE'): env['PROCESSOR_ARCHITECTURE']='AMD64'
prefix='''INCLUDE PERFETTO MODULE slices.with_context;
CREATE OR REPLACE PERFETTO TABLE target AS
 SELECT s.upid, min(s.ts) AS ts, max(s.ts+s.dur)-min(s.ts) AS dur
 FROM thread_slice s WHERE s.name GLOB 'Replay.*' AND s.dur>=0 GROUP BY s.upid;
'''
queries={
'window':prefix+'''SELECT b.upid,b.ts,b.dur/1e9 AS duration_s FROM target b;''',
'slices':'''INCLUDE PERFETTO MODULE slices.cpu_time;
INCLUDE PERFETTO MODULE slices.with_context;
SELECT s.upid,s.utid,s.name,count(*) AS calls,sum(s.dur)/1e6 AS wall_ms,
 sum(c.cpu_time)/1e6 AS cpu_ms,max(s.dur)/1e6 AS max_wall_ms
FROM thread_slice s JOIN thread_slice_cpu_time c ON c.id=s.id
WHERE s.name GLOB 'Replay.*' AND s.dur>=0 GROUP BY s.upid,s.utid,s.name ORDER BY cpu_ms DESC;''',
'threads':prefix+'''CREATE OR REPLACE PERFETTO TABLE bounds AS
 SELECT b.ts,b.dur,t.utid,t.name,t.is_main_thread FROM thread t JOIN target b ON t.upid=b.upid;
DROP TABLE IF EXISTS states_in_window;
CREATE VIRTUAL TABLE states_in_window USING SPAN_JOIN(bounds PARTITIONED utid,thread_state PARTITIONED utid);
SELECT s.utid,s.name,s.is_main_thread,s.state,sum(s.dur)/1e6 AS ms
FROM states_in_window s GROUP BY s.utid,s.name,s.is_main_thread,s.state ORDER BY ms DESC;''',
'memory':prefix+'''INCLUDE PERFETTO MODULE linux.memory.process;
SELECT m.upid,count(*) AS samples,max(m.rss)/1048576.0 AS rss_peak_mib,
 max(m.anon_rss)/1048576.0 AS anon_peak_mib,max(m.swap)/1048576.0 AS swap_peak_mib
FROM memory_rss_and_swap_per_process m JOIN target b ON m.upid=b.upid
WHERE m.ts<b.ts+b.dur AND m.ts+IIF(m.dur=-1,trace_end()-m.ts,m.dur)>b.ts GROUP BY m.upid;''',
'gc':prefix+'''SELECT s.name,count(*) AS calls,sum(s.dur)/1e6 AS wall_ms
FROM thread_slice s JOIN target b ON s.upid=b.upid
WHERE (s.name GLOB '*GC*' OR s.name GLOB '*gc*' OR s.name GLOB '*SuspendAll*')
 AND s.dur>=0 AND s.ts<b.ts+b.dur AND s.ts+s.dur>b.ts
GROUP BY s.name ORDER BY wall_ms DESC LIMIT 25;''',
'longest':'''INCLUDE PERFETTO MODULE slices.with_context;
SELECT s.process_name,s.upid,s.utid,s.ts,s.dur,s.name FROM thread_slice s
WHERE s.dur>=0 ORDER BY s.dur DESC LIMIT 20;''',
'blocked':'''SELECT s.blocked_function,count(*) AS calls,sum(s.dur)/1e6 AS wall_ms
FROM thread_state s WHERE s.state GLOB 'D*' AND s.dur>=0 GROUP BY s.blocked_function ORDER BY wall_ms DESC LIMIT 15;''',
'validation_states':'''INCLUDE PERFETTO MODULE slices.with_context;
CREATE OR REPLACE PERFETTO TABLE waits AS SELECT s.ts,s.dur,s.utid FROM thread_slice s WHERE s.name='Replay.imageValidateWait' AND s.dur>=0;
DROP TABLE IF EXISTS wait_states;
CREATE VIRTUAL TABLE wait_states USING SPAN_JOIN(waits PARTITIONED utid,thread_state PARTITIONED utid);
SELECT s.state,s.waker_utid,sum(s.dur)/1e6 AS ms FROM wait_states s GROUP BY s.state,s.waker_utid ORDER BY ms DESC;''',
}
(root/'queries.json').write_text(json.dumps(queries,indent=2),encoding='utf-8')
all_results={}
for trace in sorted(root.glob('*.pftrace')):
    results={}
    for name,sql in queries.items():
        run=subprocess.run(['python','trace_processor','--query-string',sql,str(trace)],capture_output=True,env=env)
        if run.returncode: raise RuntimeError(run.stderr.decode(errors='replace'))
        text=run.stdout.decode('utf-8-sig')
        (root/f'{trace.stem}-{name}.csv').write_text(text,encoding='utf-8')
        results[name]=list(csv.DictReader(io.StringIO(text)))
    all_results[trace.name]=results
    print(trace.name,'sections',len(results['slices']),'memory',results['memory'],flush=True)
(root/'analysis.json').write_text(json.dumps(all_results,indent=2),encoding='utf-8')
