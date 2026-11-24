"""Render the independent benchmark and native-player pixel comparisons locally."""
import argparse
import json
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument('--root', type=Path, default=Path('build/visual-independent-v2'))
root = parser.parse_args().root
summary = json.loads((root / 'summary.json').read_bytes())
cases = json.loads((root / 'validation/pixel-results.json').read_bytes())
for case in cases:
    case['times'] = sorted(int(p.name.split('-')[0]) for p in
                           (root / 'validation' / case['name'] / 'screenshots').glob('*-original.png'))
rows = []
for scene in ['images', 'images-unique', 'list', 'animation']:
    ref, vis = [next(r for r in summary if r['scene'] == scene and r['mode'] == m)
                for m in ['reference', 'visual']]
    rows.append(f'<tr><td>{scene}</td><td>{ref["bytes"]/1024:.1f} → {vis["bytes"]/1024:.1f}</td>'
                f'<td>{100*(1-vis["bytes"]/ref["bytes"]):.1f}%</td>'
                f'<td>{ref["preDrawP95Ms"]:.2f} → {vis["preDrawP95Ms"]:.2f}</td>'
                f'<td>{ref["peakPssMiB"]:.1f} → {vis["peakPssMiB"]:.1f}</td></tr>')
html = '''<!doctype html><html lang="zh-CN"><meta charset="utf-8"><title>VSC2 独立录制验证</title>
<style>body{font:16px system-ui;max-width:1200px;margin:30px auto;padding:0 20px;background:#12212c;color:#e6eff5}p{line-height:1.7}table{width:100%;border-collapse:collapse}td,th{padding:12px;text-align:left;border-bottom:1px solid #516879}.controls{display:flex;gap:16px;margin:25px 0}input{flex:1}select,button{font:inherit;padding:8px}.panes{display:grid;grid-template-columns:1fr 1fr;gap:20px}figure{margin:0;text-align:center}img{width:100%;max-height:640px;object-fit:contain}a{color:#8ae3d3}</style>
<h1>VSC2 独立录制验证</h1><p>RMX3823 / Android 16 · 全部是原生 View · 每场景、每模式 3 次 · 每次约 12 秒。表格均为中位数，箭头为 Protobuf → VSC2。性能测试没有双写。</p>
<table><tr><th>场景</th><th>文件 KiB</th><th>减少</th><th>主线程 preDraw P95 ms</th><th>进程峰值 PSS MiB</th></tr>TABLE</table>
<p>图片首次补齐约 0.74 秒，滚动中仍有短暂占位；热身后图片引用覆盖率超过 99%，末帧全部补齐。体积改善不代表 CPU、内存改善。</p>
<div class="controls"><select id="sample" aria-label="验证场景"></select><button id="play">播放</button><input id="position" type="range" min="0" value="0" aria-label="帧"><output id="time"></output></div>
<p id="result"></p><div class="panes"><figure><figcaption>采集 JSON / 独立 Python 解码基准</figcaption><img id="original" alt="基准"></figure><figure><figcaption>原生桌面 VSC2 解码与 WebP 回放</figcaption><img id="prototype" alt="VSC2"></figure></div>
<p>capture：额外双写验证同次采集，仅用于正确性，不计入性能。standalone：实际独立文件的两个解码器对照。这里播放桌面渲染截图，不是浏览器解码器；零差异不代表与手机原屏逐像素相同。</p>
<p><a href="summary.json">性能数据</a> · <a href="coverage.json">图片覆盖率</a> · <a href="validation/pixel-results.json">逐像素结果</a></p>
<script>const cases=DATA,$=id=>document.getElementById(id);let timer=null;
cases.forEach((c,i)=>$('sample').add(new Option(c.name,i)));
function stop(){clearTimeout(timer);timer=null;$('play').textContent='播放'}
function draw(){const c=cases[+$('sample').value],t=c.times[+$('position').value];$('time').textContent=t+' ms';for(const k of ['original','prototype'])$(k).src='validation/'+c.name+'/screenshots/'+t+'-'+k+'.png';$('result').textContent=c.comparedTimestamps+' 个时间点，差异像素 '+c.differentPixels}
function change(){stop();$('position').max=cases[+$('sample').value].times.length-1;$('position').value=0;draw()}
function tick(){const c=cases[+$('sample').value],i=+$('position').value;if(i>=c.times.length-1){stop();return}timer=setTimeout(()=>{$('position').value=i+1;draw();tick()},Math.max(20,c.times[i+1]-c.times[i]))}
$('sample').onchange=change;$('position').oninput=()=>{stop();draw()};$('play').onclick=()=>{if(timer){stop();return}if(+$('position').value>=+$('position').max)$('position').value=0;draw();$('play').textContent='暂停';tick()};change();</script></html>'''
(root / 'index.html').write_text(html.replace('TABLE', ''.join(rows)).replace('DATA', json.dumps(cases)), encoding='utf-8')
