import json
from pathlib import Path
from visual_live_decode import decode

root=Path('build/visual-live/final-validation')
root.mkdir(parents=True,exist_ok=True)
cases=[]
for scene in ['images','list','animation']:
    name=f'{scene}-paired-json-6-0'
    source=root.parent/(name+'.vsc2')
    destination=root/name
    destination.mkdir(exist_ok=True)
    (destination/'bridge.replay').write_text(json.dumps(decode(source.read_bytes()),separators=(',',':')),encoding='utf-8')
    cases.append(dict(name=name,source=str(source.with_suffix('.replay').resolve())))
(root/'cases.json').write_text(json.dumps(cases),encoding='utf-8')
