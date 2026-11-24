"""Compare isolated before/after VSC2 runs and separately recorded Perfetto evidence."""
import argparse,json,statistics
from pathlib import Path
from summarize_visual_independent import summarize

p=argparse.ArgumentParser()
p.add_argument('--before',type=Path,default=Path('build/visual-cpu-before'))
p.add_argument('--after',type=Path,default=Path('build/visual-cpu-verified'))
a=p.parse_args()
before=summarize(a.before);after=summarize(a.after)
comparison=[]
for b in before:
    matches=[r for r in after if r['scene']==b['scene'] and r['mode']==b['mode']]
    if not matches: continue
    n=matches[0]
    comparison.append(dict(scene=b['scene'],before=b,after=n))
    print(b['scene'],'capture',b['captureCount'],n['captureCount'],'allocMiB',round(b.get('allocatedMiB',0),1),round(n.get('allocatedMiB',0),1),'gcMs',b.get('gcTimeMs'),n.get('gcTimeMs'))
(a.after/'comparison.json').write_text(json.dumps(comparison,indent=2),encoding='utf-8')
trace_comparison=[]
roots=[Path(str(r)+'-traces') for r in [a.before,a.after]]
if all((r/'analysis.json').exists() for r in roots):
    traces=[json.loads((r/'analysis.json').read_bytes()) for r in roots]
    for name,b in traces[0].items():
        if name not in traces[1]: continue
        values=[]
        for data in [b,traces[1][name]]:
            def cpu(predicate): return sum(float(x['ms']) for x in data['threads'] if x['state']=='Running' and predicate(x))
            def section(name): return sum(float(x['cpu_ms']) for x in data['slices'] if x['name']==name)
            values.append(dict(mainCpuMs=cpu(lambda x:x['is_main_thread']=='1'),writerCpuMs=cpu(lambda x:x['name']=='replay-recorder'),
                captureCpuMs=section('Replay.tree')+section('Replay.imagePoll'),visualCpuMs=section('Replay.visualScene'),
                rasterCalls=sum(int(x['calls']) for x in data['slices'] if x['name']=='Replay.imageRaster')))
            if data.get('window'):
                seconds=float(data['window'][0]['duration_s'])
                values[-1]['durationSeconds']=seconds
                for key in ['mainCpuMs','writerCpuMs','captureCpuMs','visualCpuMs']:
                    values[-1][key+'PerSecond']=values[-1][key]/seconds
        trace_comparison.append(dict(trace=name,before=values[0],after=values[1]))
        print(name,values)
(a.after/'trace-comparison.json').write_text(json.dumps(trace_comparison,indent=2),encoding='utf-8')
