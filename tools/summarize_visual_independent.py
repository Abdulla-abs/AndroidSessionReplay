"""Summaries and visible-image coverage for independent, equally configured Android runs."""
import argparse,json,statistics
from pathlib import Path
from visual_live_decode import decode
from visual_scene_prototype import compile_scene

def read(p): return json.loads(p.read_bytes())
def median(v): return statistics.median(v)
def coverage(document,resolved=False):
    if resolved:
        meta,frames,_=compile_scene(document)
        rows=[]
        for ts,items,_ in frames:
            styles=[meta[3][item[1]] for item in items if meta[3][item[1]][0]=='image']
            rows.append((ts,len(styles),sum(s[2] is not None for s in styles)))
    else:
        rows=[]
        for frame in document['frames']:
            nodes=[n for w in frame['windows'] for n in w['nodes'] if n['type']=='image']
            rows.append((frame['timestampMs'],len(nodes),sum(n.get('resourceId') is not None for n in nodes)))
    warm=[r for r in rows if r[0]>=2000 and r[1]]
    total_time=ready_time=0
    for a,b in zip(rows,rows[1:]):
        dt=max(0,b[0]-max(2000,a[0]))
        total_time+=dt*a[1];ready_time+=dt*a[2]
    return dict(firstCompleteMs=next((ts for ts,total,ready in rows if total and total==ready),None),
                after2sPercent=100*sum(r[2] for r in warm)/sum(r[1] for r in warm) if warm else None,
                after2sTimePercent=100*ready_time/total_time if total_time else None,
                lastImages=rows[-1][1],lastReady=rows[-1][2],resources=len(document.get('resources',[])))

def summarize(root):
    rows=[];coverages={}
    for scene in ['images','images-unique','list','animation']:
        for mode in ['none','reference','visual']:
            files=sorted(root.glob(f'{scene}-{mode}-6-[0-9].json'))
            if not files: continue
            runs=[read(p) for p in files]
            row=dict(scene=scene,mode=mode,runs=len(runs),
                peakPssMiB=median(max(x['pssKb'] for x in r['memory'])/1024 for r in runs),
                peakJavaMiB=median(max(x['javaBytes'] for x in r['memory'])/1024**2 for r in runs),
                peakNativeMiB=median(max(x['nativeBytes'] for x in r['memory'])/1024**2 for r in runs),
                frameP95Ms=median(sorted(r['frameIntervalsMs'])[min(len(r['frameIntervalsMs'])-1,int(len(r['frameIntervalsMs'])*.95))] for r in runs))
            if mode!='none':
                row.update(bytes=median(r['bytes'] for r in runs),bytesPerSecond=median(r['bytes']/(r['durationMs']/1000) for r in runs),
                    durationMs=median(r['durationMs'] for r in runs),frames=median(r['frames'] for r in runs),
                    preDrawP95Ms=median(r['preDraw']['p95Ms'] for r in runs),captureAverageMs=median(r['capture']['averageMs'] for r in runs),
                    captureP95Ms=median(r['capture']['p95Ms'] for r in runs),finalizeMs=median(r['finalizeMs'] for r in runs),dropped=sum(r['dropped'] for r in runs))
                row['captureCount']=median(r['capture']['count'] for r in runs)
                for field,key,scale in [('allocatedMiB','art.gc.bytes-allocated',1024**2),('gcTimeMs','art.gc.gc-time',1),('gcCount','art.gc.gc-count',1),('blockingGcMs','art.gc.blocking-gc-time',1)]:
                    values=[(int(r['runtimeAfter'][key])-int(r['runtimeBefore'][key]))/scale for r in runs if r.get('runtimeAfter',{}).get(key) is not None and r.get('runtimeBefore',{}).get(key) is not None]
                    if values: row[field]=median(values)
                per_run=[]
                for p in files:
                    if mode=='visual': doc=decode(p.with_suffix('.replay.vsc').read_bytes())
                    else:
                        exported=root/'reference-export'/p.stem/'resolved.json'
                        if not exported.exists(): continue
                        doc=read(exported)
                    c=coverage(doc,resolved=mode=='reference');coverages[p.stem]=c;per_run.append(c)
                if per_run and scene!='list':
                    row.update(coverageAfter2sPercent=median(c['after2sPercent'] for c in per_run),
                        coverageAfter2sTimePercent=median(c['after2sTimePercent'] for c in per_run),
                        firstCompleteMs=median(c['firstCompleteMs'] for c in per_run if c['firstCompleteMs'] is not None),
                        completeLastFrame=all(c['lastImages']>0 and c['lastImages']==c['lastReady'] for c in per_run))
            rows.append(row)
    (root/'summary.json').write_text(json.dumps(rows,indent=2),encoding='utf-8')
    (root/'coverage.json').write_text(json.dumps(coverages,indent=2),encoding='utf-8')
    for r in rows: print(r['scene'],r['mode'],round(r.get('bytes',0)/1024,1),'KiB',round(r.get('preDrawP95Ms',0),2),'ms',round(r['peakPssMiB'],1),'MiB',r.get('coverageAfter2sPercent'))
    return rows

if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('--root',type=Path,default=Path('build/visual-independent-v2'))
    summarize(parser.parse_args().root)
