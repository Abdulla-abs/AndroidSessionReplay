"""Summarize measured live runs without conflating paired and visual-only overhead."""
import json
import statistics
from pathlib import Path

ROOT=Path('build/visual-live')
def read(path): return json.loads(path.read_bytes())
def median(values): return statistics.median(values)
def p95(values): return sorted(values)[min(len(values)-1,int(len(values)*.95))]

def summarize():
    rows=[]
    for scene in ['images','list','animation']:
        for mode,level in [('none',1),('reference',1),('paired',1),('paired',6)]:
            files=sorted(ROOT.glob(f'{scene}-{mode}-{level}-[0-9].json'))
            if not files: continue
            runs=[read(p) for p in files]
            row=dict(scene=scene,mode=mode,level=level,runs=len(runs),
                     pssPeakMiB=median(max(m['pssKb'] for m in r['memory'])/1024 for r in runs),
                     javaPeakMiB=median(max(m['javaBytes'] for m in r['memory'])/1024**2 for r in runs),
                     nativePeakMiB=median(max(m['nativeBytes'] for m in r['memory'])/1024**2 for r in runs),
                     frameIntervalP95Ms=median(p95(r['frameIntervalsMs']) for r in runs))
            if mode!='none':
                row.update(referenceBytes=median(r['bytes'] for r in runs),frames=median(r['frames'] for r in runs),
                           dropped=sum(r['dropped'] for r in runs),
                           captureAverageMs=median(r['capture']['averageMs'] for r in runs),
                           captureP95Ms=median(r['capture']['p95Ms'] for r in runs),
                           preDrawP95Ms=median(r['preDraw']['p95Ms'] for r in runs),
                           finalizeMs=median(r['finalizeMs'] for r in runs),queuePeak=max(r['queuePeak'] for r in runs))
            if mode=='paired':
                stats=[read(p.with_suffix('.vsc2.stats.json')) for p in files]
                row.update(visualBytes=median(s['bytes'] for s in stats),resourceBytes=median(s['resourceBytes'] for s in stats),
                           reductionPercent=median(100*(1-s['bytes']/r['bytes']) for r,s in zip(runs,stats)),
                           sceneEncodeMsPerFrame=median(s['encodeMs']/s['frames'] for s in stats),
                           compressionMs=median(s['compressMs'] for s in stats),maxRawSegmentBytes=max(s['peakSegmentBytes'] for s in stats))
            rows.append(row)
    (ROOT/'summary.json').write_text(json.dumps(rows,indent=2),encoding='utf-8')
    for r in rows:
        print(r['scene'],r['mode'],r['level'],'KiB',round(r.get('visualBytes',r.get('referenceBytes',0))/1024,1),
              'preDrawP95',round(r.get('preDrawP95Ms',0),2),'PSS',round(r['pssPeakMiB'],1),
              'reduction',round(r.get('reductionPercent',0),1))
    return rows

if __name__=='__main__': summarize()
