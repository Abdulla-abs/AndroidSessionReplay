"""Local, interactive report for isolated VSC2 CPU/memory optimization runs."""
import argparse,json
from pathlib import Path

p=argparse.ArgumentParser();p.add_argument('--root',type=Path,default=Path('build/visual-cpu-verified'))
root=p.parse_args().root
comparison=json.loads((root/'comparison.json').read_bytes())
cases=json.loads((root/'validation/pixel-results.json').read_bytes())
labels={'images':'图片密集','images-unique':'48 个图片裁剪','list':'长列表','animation':'动画'}
rows=[]
for c in comparison:
    b,n=c['before'],c['after']
    rows.append(f'<tr><td>{labels[c["scene"]]}</td><td>{b["allocatedMiB"]:.1f} → {n["allocatedMiB"]:.1f}</td>'
        f'<td>{b["peakPssMiB"]:.1f} → {n["peakPssMiB"]:.1f}</td><td>{b["preDrawP95Ms"]:.2f} → {n["preDrawP95Ms"]:.2f}</td>'
        f'<td>{b["bytes"]/1024:.1f} → {n["bytes"]/1024:.1f}</td></tr>')
for c in cases:
    c['times']=sorted(int(p.name.split('-')[0]) for p in (root/'validation'/c['name']/'screenshots').glob('*-original.png'))
html='''<!doctype html><html lang="zh-CN"><meta charset="utf-8"><title>原生录制 CPU 与内存优化</title>
<style>body{font:16px system-ui;max-width:1200px;margin:28px auto;padding:0 20px;background:#12212c;color:#e6eff5}p{line-height:1.7}table{width:100%;border-collapse:collapse}td,th{padding:12px;text-align:left;border-bottom:1px solid #516879}.controls{display:flex;gap:16px;margin:25px 0}input{flex:1}select,button{font:inherit;padding:8px}.panes{display:grid;grid-template-columns:1fr 1fr;gap:20px}figure{margin:0;text-align:center}img{width:100%;max-height:640px;object-fit:contain}a{color:#8ae3d3}</style>
<h1>原生录制 CPU 与内存优化</h1>
<p>2026-11-12 · RMX3823 / Android 16 · 全部原生 View · 每场景三次，中位数。箭头为优化前 → 优化后，均独立写入 VSC2，没有双写和系统追踪干扰。场景采样 100 ms、图片质量与预算保持不变。</p>
<table><tr><th>场景</th><th>Java 累计分配 MiB</th><th>进程峰值 PSS MiB</th><th>preDraw P95 ms</th><th>文件 KiB</th></tr>TABLE</table>
<p>补采不再无条件遍历整树；实际 Drawable、隐私变化和周期检查点仍会采集场景。Java 累计分配不是常驻堆大小；单次主线程 P95 与总 CPU 时间也不是同一指标。Perfetto 使用另一组诊断录制。</p>
<div class="controls"><select id="sample" aria-label="验证场景"></select><button id="play">播放</button><input id="position" type="range" min="0" value="0" aria-label="帧"><output id="time"></output></div>
<p id="result"></p><div class="panes"><figure><figcaption>同次采集 / Python 解码基准</figcaption><img id="original" alt="基准"></figure><figure><figcaption>优化后独立 VSC2 原生回放</figcaption><img id="prototype" alt="VSC2"></figure></div>
<p>capture 验证同次采集的编码一致性，standalone 验证实际独立文件的双解码器一致性。不是优化前后在相同时刻的手机截图对照；无法据此声称与手机原屏逐像素相同。</p>
<p><a href="comparison.json">普通性能对比</a> · <a href="trace-comparison.json">Perfetto CPU 对比</a> · <a href="coverage.json">图片覆盖率</a> · <a href="validation/pixel-results.json">像素验证</a></p>
<script>const cases=DATA,$=id=>document.getElementById(id);let timer=null;
cases.forEach((c,i)=>$('sample').add(new Option(c.name,i)));
function stop(){clearTimeout(timer);timer=null;$('play').textContent='播放'}
function draw(){const c=cases[+$('sample').value],t=c.times[+$('position').value];$('time').textContent=t+' ms';for(const k of ['original','prototype'])$(k).src='validation/'+c.name+'/screenshots/'+t+'-'+k+'.png';$('result').textContent=c.comparedTimestamps+' 个时间点，差异像素 '+c.differentPixels}
function change(){stop();$('position').max=cases[+$('sample').value].times.length-1;$('position').value=0;draw()}
function tick(){const c=cases[+$('sample').value],i=+$('position').value;if(i>=c.times.length-1){stop();return}timer=setTimeout(()=>{$('position').value=i+1;draw();tick()},Math.max(20,c.times[i+1]-c.times[i]))}
$('sample').onchange=change;$('position').oninput=()=>{stop();draw()};$('play').onclick=()=>{if(timer){stop();return}if(+$('position').value>=+$('position').max)$('position').value=0;draw();$('play').textContent='暂停';tick()};change();</script></html>'''
(root/'index.html').write_text(html.replace('TABLE',''.join(rows)).replace('DATA',json.dumps(cases)),encoding='utf-8')
