"""Strict VSC2 research decoder and existing-renderer bridge. No source recording needed."""
import argparse
import base64
import copy
import hashlib
import io
import json
import struct
import zlib
from pathlib import Path
from visual_scene_prototype import bridge

MAX_CHUNK = 32 * 1024 * 1024


def chunks(data):
    if data[:4] != b'VSC2':
        raise ValueError('bad magic')
    pos = 4
    ended = False
    while pos < len(data):
        if ended or pos + 14 > len(data):
            raise ValueError('trailing/truncated chunk')
        kind, codec, raw_len, size, crc = struct.unpack_from('>BBIII', data, pos)
        pos += 14
        if max(raw_len, size) > MAX_CHUNK or pos + size > len(data):
            raise ValueError('invalid length')
        payload = data[pos:pos+size]
        pos += size
        if codec == 1:
            dec = zlib.decompressobj()
            raw = dec.decompress(payload, raw_len+1)
            if not dec.eof or dec.unused_data or dec.unconsumed_tail:
                raise ValueError('invalid zlib stream')
        elif codec == 0:
            raw = payload
        else:
            raise ValueError('unknown codec')
        if len(raw) != raw_len or zlib.crc32(raw) != crc:
            raise ValueError('checksum/length mismatch')
        ended = kind == 255
        if ended and raw:
            raise ValueError('nonempty end marker')
        yield kind, raw
    if not ended:
        raise ValueError('missing end marker')


def decode(data):
    header = None
    events, frames, styles, clips = [], [], [], []
    resources, hashes = [], {}
    for kind, raw in chunks(data):
        if kind == 0:
            if header is not None:
                raise ValueError('duplicate header')
            header = json.loads(raw)
        elif kind == 2:
            length, = struct.unpack_from('>I',raw)
            resource = json.loads(raw[4:4+length])
            image = raw[4+length:]
            if image:
                digest = hashlib.sha256(image).hexdigest()
                if digest != resource['sha256']:
                    raise ValueError('asset hash mismatch')
                hashes[digest] = image
            resources.append(resource)
        elif kind == 3:
            batch=json.loads(raw)
            events.extend(batch if isinstance(batch,list) else [batch])
        elif kind == 1:
            local_styles, local_clips, records = json.loads(raw)
            for index, program in enumerate(local_clips):
                if len(program) != 5 or not -1 <= program[0] < index:
                    raise ValueError('invalid/cyclic clip program')
            style_offset, clip_offset = len(styles), len(clips)
            styles.extend(local_styles)
            clips.extend([[c[0]+clip_offset if c[0]>=0 else -1,*c[1:]] for c in local_clips])
            state, order, info = {}, [], None
            for index, (ts, ops, new_info) in enumerate(records):
                if index == 0 and (not ops or ops[0][0] != 0 or new_info is None):
                    raise ValueError('segment missing checkpoint')
                if new_info is not None:
                    info = new_info
                for op in ops:
                    if op[0] == 0:
                        state = {i[0]: i for i in op[1]}
                        order = list(state)
                    elif op[0] == 1:
                        item = op[1]
                        if item[0] not in state: order.append(item[0])
                        state[item[0]] = item
                    elif op[0] == 2:
                        for ident in op[1]:
                            del state[ident]; order.remove(ident)
                    elif op[0] == 4:
                        for ident in op[1]:
                            item = state[ident].copy()
                            for field in (2,4): item[field] += op[2]
                            for field in (3,5): item[field] += op[3]
                            state[ident] = item
                    elif op[0] == 5:
                        order = op[1]
                    else:
                        raise ValueError('unknown operation')
                if len(order) != len(set(order)) or set(order) != set(state):
                    raise ValueError('invalid order')
                items = copy.deepcopy([state[i] for i in order])
                for item in items:
                    if not 0 <= item[1] < len(local_styles) or not -1 <= item[6] < len(local_clips):
                        raise ValueError('invalid dictionary reference')
                    item[1] += style_offset
                    if item[6] >= 0: item[6] += clip_offset
                frames.append([ts,items,[None,info,None,None,None]])
        elif kind != 255:
            raise ValueError('unknown chunk')
    if header is None or not frames:
        raise ValueError('missing scene/header')
    doc = bridge([header,max(f[0] for f in frames),events,styles,[],clips], frames)
    for r in resources:
        image=hashes.get(r.get('sha256'))
        if image is None: raise ValueError('missing resource bytes')
        if r.get('mimeType')=='image/webp':
            # Renderer-oracle adapter only: decode NEW resource bytes, never source PNG.
            from PIL import Image
            target=io.BytesIO()
            Image.open(io.BytesIO(image)).save(target,format='PNG')
            image=target.getvalue()
            r['mimeType']='image/png'; r['sha256']=hashlib.sha256(image).hexdigest(); r['byteSize']=len(image)
        r['data']=base64.b64encode(image).decode()
    doc['resources']=resources
    return doc


if __name__ == '__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('source',type=Path)
    parser.add_argument('output',type=Path)
    args=parser.parse_args()
    args.output.parent.mkdir(parents=True,exist_ok=True)
    args.output.write_text(json.dumps(decode(args.source.read_bytes()),separators=(',',':')),encoding='utf-8')
