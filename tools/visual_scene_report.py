"""Build a local, offline replay comparison viewer from Compose screenshots."""
import argparse
import json
from pathlib import Path


def generate(root):
    sizes = json.loads((root / "size-results.json").read_text())
    pixels = {r["name"]: r for r in json.loads((root / "pixel-results.json").read_text())}
    rows = []
    for entry in sizes:
        name = entry["name"]
        times = sorted(int(p.name.split("-")[0]) for p in (root / name / "screenshots").glob("*-original.png"))
        rows.append({**entry, "pixels": pixels[name], "timestamps": times})
    data = json.dumps(rows, ensure_ascii=False).replace("<", "\\u003c")
    html = """<!doctype html><html lang="zh-CN"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>视觉场景原型对照</title>
<style>
*{box-sizing:border-box}body{font:16px system-ui,sans-serif;background:#101820;color:#e7edf2;margin:0;padding:24px}
main{max-width:1120px;margin:auto}h1{font-size:26px;margin:0 0 8px}p{color:#afbdca;line-height:1.6}
.controls{display:flex;gap:12px;align-items:center;flex-wrap:wrap;margin:24px 0}button,select{font:inherit;background:#263644;color:white;border:1px solid #627888;border-radius:6px;padding:8px 12px}
input{flex:1;min-width:180px;accent-color:#73dfc5}.stats{display:grid;grid-template-columns:repeat(4,1fr);gap:12px}.stats div{background:#1a2834;padding:16px;border-radius:8px}.stats strong{display:block;font-size:23px;margin-top:8px}.stats span{color:#afbdca;font-size:14px}
.panes{display:grid;grid-template-columns:1fr 1fr;gap:20px;margin-top:20px}figure{margin:0;text-align:center;background:#1a2834;border-radius:8px;overflow:hidden}figcaption{padding:12px}img{display:block;width:100%;height:auto;max-height:640px;object-fit:contain;background:#1e1e1e}
#verdict{color:#73dfc5}small{color:#afbdca}a{color:#8cdec9}@media(max-width:650px){body{padding:12px}.stats{grid-template-columns:1fr 1fr}.panes{gap:8px}}
</style><main><h1>视觉场景原型 · 回放对照</h1>
<p>左侧为原录制，右侧为 VSC1 解码结果。两侧均由同一个桌面播放器绘制。此页面播放测试导出的截图，用于核对视觉效果，不是浏览器版 VSC1 解码器。</p>
<div class="controls"><label for="case">样本</label><select id="case"></select><button id="play">播放</button><input id="time" type="range" min="0" value="0" aria-label="回放帧"><output id="stamp"></output></div>
<div class="stats"><div><span>现有 Protobuf 编码</span><strong id="old"></strong></div><div><span>VSC1 · 分段恢复版</span><strong id="new"></strong></div><div><span>VSC1 · 最小归档版</span><strong id="archive"></strong></div><div><span>检查点 / 公共位移</span><strong id="ops"></strong></div></div>
<p id="verdict"></p><small id="provenance"></small>
<div class="panes"><figure><figcaption>原录制回放</figcaption><img id="original" alt="原录制的播放器截图"></figure><figure><figcaption>原型解码后的回放</figcaption><img id="prototype" alt="视觉场景原型的播放器截图"></figure></div>
<p>体积包含包头、时间索引、事件、样式、裁剪表、资源和校验信息。分段版每隔最多 3 秒或 32 帧写入检查点；归档版从会话起点恢复。SDK 的采集耗时和内存尚未进行实机测量。</p>
<p><a href="size-results.json">完整体积结果</a> · <a href="pixel-results.json">像素检查结果</a> · <a id="download">下载 VSC1 分段包</a></p>
</main><script>const data=DATA;
const $=id=>document.getElementById(id), select=$('case'), slider=$('time');let timer=null;
data.forEach((r,i)=>{const o=document.createElement('option');o.value=i;o.textContent=r.name;select.append(o)});
const bytes=x=>x.toLocaleString()+' B';
function stop(){clearTimeout(timer);timer=null;$('play').textContent='播放'}
function frame(){const r=data[+select.value],t=r.timestamps[+slider.value];$('stamp').textContent=(t/1000).toFixed(3)+' s';for(const side of ['original','prototype'])$(side).src=r.name+'/screenshots/'+t+'-'+side+'.png'}
function change(){stop();const r=data[+select.value];slider.max=r.timestamps.length-1;slider.value=0;$('old').textContent=bytes(r.current_protobuf_bytes);$('new').textContent=bytes(r.selected.bytes);$('archive').textContent=bytes(r.archive.bytes);$('ops').textContent=r.selected.operations.segments+' / '+(r.selected.operations['4']||0);$('verdict').textContent=r.pixels.comparedTimestamps+' 个时刻，差异像素总数 '+r.pixels.differentPixels;$('provenance').textContent='样本来源：'+r.provenance+'；完整时长 '+(r.duration_ms/1000).toFixed(3)+' s；比较范围为已记录画面，非原 App 屏幕。';$('download').href=r.name+'/recording.vscene';frame()}
function tick(){const r=data[+select.value],i=+slider.value;if(i>=r.timestamps.length-1){stop();return}timer=setTimeout(()=>{slider.value=i+1;frame();tick()},Math.max(20,r.timestamps[i+1]-r.timestamps[i]))}
$('play').onclick=()=>{if(timer){stop();return}if(+slider.value>=+slider.max)slider.value=0;frame();$('play').textContent='暂停';tick()};select.onchange=change;slider.oninput=()=>{stop();frame()};change();
</script></html>""".replace("DATA", data)
    (root / "index.html").write_text(html, encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path("build/visual-prototype"))
    generate(parser.parse_args().root)
