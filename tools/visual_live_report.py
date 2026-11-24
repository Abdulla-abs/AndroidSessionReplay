"""Local interactive screenshot comparison; no claim of a browser-native VSC2 player."""
import json
from pathlib import Path
from summarize_visual_live import summarize

root=Path('build/visual-live')
summary=summarize()
pixels=json.loads((root/'final-validation/pixel-results.json').read_bytes())
rows=[]
for entry in pixels:
    name=entry['name']
    times=sorted(int(p.name.split('-')[0]) for p in (root/'final-validation'/name/'screenshots').glob('*-original.png'))
    rows.append({**entry,'times':times})
labels={'images':'图片密集页','list':'长列表','animation':'动画'}
table=''.join(f'<tr><td>{labels[r["scene"]]}</td><td>{r["referenceBytes"]/1024:.1f} KiB</td><td>{r["visualBytes"]/1024:.1f} KiB</td><td>{r["reductionPercent"]:.1f}%</td></tr>' for r in summary if r['mode']=='paired' and r['level']==6)
html='''<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Android 实时视觉录制验证</title>
<style>body{background:#101820;color:#e6edf3;font:16px system-ui;margin:24px auto;max-width:1100px;padding:0 20px}p{line-height:1.6;color:#b5c4cf}table{border-collapse:collapse;width:100%}td,th{text-align:left;border-bottom:1px solid #40515f;padding:12px}.controls{display:flex;gap:15px;margin:24px 0;align-items:center}select,button{font:inherit;padding:8px;background:#263947;color:white;border:1px solid #647d91}input{flex:1}.panes{display:grid;grid-template-columns:1fr 1fr;gap:18px}figure{margin:0;background:#1c2a36;text-align:center}figcaption{padding:12px}img{width:100%;max-height:640px;object-fit:contain}a{color:#8bdfce}.notice{border-left:4px solid #e0ac62;padding:10px 18px;background:#252b30}@media(max-width:600px){body{padding:0 10px}.controls{flex-wrap:wrap}}</style>
<h1>Android 实时视觉录制验证</h1><p>RMX3823 / Android 16 · 每次 12 秒 · 100 ms 采样 · 新格式：分段视觉场景、公共位移、独立资源、事件批处理。Deflate 6 + 无损 WebP。</p>
<table><thead><tr><th>场景</th><th>同次 Protobuf</th><th>VSC2</th><th>减少</th></tr></thead><tbody>TABLE</tbody></table>
<p class="notice">当前是双写原型。性能数据包含原编码器，不能当作新格式独立运行的开销。逐像素一致证明新编码保留采集结果；图片网格的原始采集仍有大量占位图，尚不等于完整复原手机画面。</p>
<div class="controls"><select id="sample" aria-label="场景"></select><button id="play">播放</button><input id="position" type="range" min="0" value="0" aria-label="回放帧"><output id="time"></output></div>
<p id="result"></p><div class="panes"><figure><figcaption>同次 JSON 采集基准</figcaption><img id="original" alt="原始采集回放"></figure><figure><figcaption>VSC2 解码回放</figcaption><img id="prototype" alt="新格式回放"></figure></div>
<p>此页播放桌面播放器输出的截图，用于验证回放；不是浏览器 VSC2 解码器。画面基准使用保留背景色的 JSON，体积表使用另一组同次 Protobuf 双写数据。</p>
<p><a href="summary.json">实机性能数据</a> · <a href="codec-results.json">手机算法对比</a> · <a href="final-validation/pixel-results.json">像素验证</a></p>
<script>const cases=DATA,$=id=>document.getElementById(id);let timer=null;
cases.forEach((c,i)=>$('sample').add(new Option(c.name,i)));
function stop(){clearTimeout(timer);timer=null;$('play').textContent='播放'}
function draw(){const c=cases[+$('sample').value],t=c.times[+$('position').value];$('time').textContent=t+' ms';for(const label of ['original','prototype'])$(label).src='final-validation/'+c.name+'/screenshots/'+t+'-'+label+'.png';$('result').textContent=c.comparedTimestamps+' 个时间点；差异像素 '+c.differentPixels;}
function change(){stop();$('position').max=cases[+$('sample').value].times.length-1;$('position').value=0;draw()}
function tick(){const c=cases[+$('sample').value],i=+$('position').value;if(i>=c.times.length-1){stop();return}timer=setTimeout(()=>{$('position').value=i+1;draw();tick()},Math.max(20,c.times[i+1]-c.times[i]))}
$('sample').onchange=change;$('position').oninput=()=>{stop();draw()};$('play').onclick=()=>{if(timer){stop();return}if(+$('position').value>=+$('position').max)$('position').value=0;draw();$('play').textContent='暂停';tick()};change();</script></html>'''
(root/'index.html').write_text(html.replace('TABLE',table).replace('DATA',json.dumps(rows)),encoding='utf-8')
