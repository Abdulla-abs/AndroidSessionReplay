"""Prepare reference exports and direct-native-player pixel oracles separately from perf runs."""
import argparse,json
from pathlib import Path
from visual_live_decode import decode

parser=argparse.ArgumentParser()
parser.add_argument('--root',type=Path,default=Path('build/visual-independent-v2'))
args=parser.parse_args();root=args.root
exports=root/'reference-export';exports.mkdir(parents=True,exist_ok=True)
(exports/'cases.json').write_text(json.dumps([dict(name=p.name.removesuffix('.replay.pb'),source=str(p.resolve())) for p in sorted(root.glob('*-reference-*.replay.pb'))]),encoding='utf-8')
validation=root/'validation';validation.mkdir(exist_ok=True)
cases=[]
for scene in ['images','images-unique','list','animation']:
    source=root/f'{scene}-paired-json-6-0.replay'
    if source.exists(): cases.append(dict(name=f'{scene}-capture',source=str(source.resolve()),candidate=str(source.with_suffix('.vsc2').resolve())))
    standalone=root/f'{scene}-visual-6-0.replay.vsc'
    if standalone.exists():
        bridge=validation/f'{scene}-python-oracle.replay'
        bridge.write_text(json.dumps(decode(standalone.read_bytes()),separators=(',',':')),encoding='utf-8')
        cases.append(dict(name=f'{scene}-standalone',source=str(bridge.resolve()),candidate=str(standalone.resolve())))
(validation/'cases.json').write_text(json.dumps(cases),encoding='utf-8')
