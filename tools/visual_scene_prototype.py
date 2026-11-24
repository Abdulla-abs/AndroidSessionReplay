"""Independent VSC1 research codec: visual items, shared translation, binary assets.

Input is a resolved timeline exported by VisualScenePrototypeTest. No original
tree or resource IDs are required by the decoder. bridge.replay is only an
adapter for the existing Compose renderer used as a visual comparison oracle.
Requires msgpack; Brotli and Zstd are optional comparison codecs.
"""
import argparse
import base64
import collections
import copy
import hashlib
import json
import math
import struct
from pathlib import Path

import msgpack
from replay_compression_lab import codecs, compact


def pack(value):
    return msgpack.packb(value, use_bin_type=True)


def unpack(value):
    return msgpack.unpackb(value, raw=False, strict_map_key=False)


def f32(value):
    return struct.unpack("f", struct.pack("f", value))[0]


def number(value):
    if not math.isfinite(value):
        raise ValueError("non-finite coordinate")
    # Exact integers use MessagePack's variable-width integer representation.
    return int(value) if int(value) == value else value


def assets_from(resources):
    assets, aliases, hashes = [], {}, {}
    for resource in resources:
        if resource.get("data") is None:
            continue
        data = base64.b64decode(resource["data"], validate=True)
        digest = hashlib.sha256(data).digest()
        if digest not in hashes:
            hashes[digest] = len(assets)
            assets.append([digest, resource.get("mimeType", "image/png"),
                           resource.get("width", 0), resource.get("height", 0), data])
        aliases[resource["id"]] = "r" + str(hashes[digest])
    for resource in resources:
        if resource["id"] not in aliases and resource.get("sha256"):
            digest = bytes.fromhex(resource["sha256"])
            if digest in hashes:
                aliases[resource["id"]] = "r" + str(hashes[digest])
    return assets, aliases


def compile_scene(document, prune=True):
    styles, style_ids, identities, frames = [], {}, {}, []
    clips, clip_ids = [], {}
    assets, aliases = assets_from(document.get("resources", []))
    stats = collections.Counter()
    for frame in document["frames"]:
        items = []
        windows = frame.get("windows", [])
        layers = []
        sources = windows if windows else [{"nodes": frame.get("nodes", []), "id": "main"}]
        for layer, window in enumerate(sources):
            metadata = {k: v for k, v in window.items() if k != "nodes"} if windows else {}
            layers.append(metadata)
            nodes = {n["id"]: n for n in window.get("nodes", [])}
            roots = [n["id"] for n in nodes.values() if n.get("parentId") is None]
            if not windows:
                roots = frame.get("rootIds", roots)
            visited = set()

            def visit(ident, alpha, clip, depth=0, ancestor_clip=-1):
                if depth > 256 or ident in visited:
                    return
                visited.add(ident)
                n = nodes[ident]
                stats["visited_nodes"] += 1
                if n.get("visibility", "visible").lower() != "visible":
                    stats["invisible_subtrees"] += 1
                    return
                alpha = max(0, min(1, f32(alpha * f32(n.get("alpha", 1)))))
                rect = [n[k] for k in ("left", "top", "right", "bottom")]
                clipped = [max(rect[0], clip[0]), max(rect[1], clip[1]),
                           min(rect[2], clip[2]), min(rect[3], clip[3])]
                if alpha <= 0 or clipped[2] <= clipped[0] or clipped[3] <= clipped[1]:
                    stats["empty_subtrees"] += 1
                    return
                kind = n.get("type", "view")
                structural = kind.lower() in ("container", "view", "recyclerview")
                if prune and structural and n.get("backgroundColorArgb") is None:
                    stats["removed_structural_items"] += 1
                else:
                    key = (window.get("id", "main"), ident)
                    if key not in identities:
                        identities[key] = len(identities)
                    resource = n.get("resourceId")
                    style = [kind, n.get("text"), aliases.get(resource, resource),
                             n.get("backgroundColorArgb"), alpha]
                    encoded = pack(style)
                    if encoded not in style_ids:
                        style_ids[encoded] = len(styles)
                        styles.append(style)
                    items.append([identities[key], style_ids[encoded],
                                  *map(number, rect), ancestor_clip, layer])
                    stats["visual_items"] += 1
                if n.get("children"):
                    program = [ancestor_clip, *map(number, clipped)]
                    signature = pack(program)
                    if signature not in clip_ids:
                        clip_ids[signature] = len(clips)
                        clips.append(program)
                    for child in n["children"]:
                        visit(child, alpha, clipped, depth + 1, clip_ids[signature])

            # Hidden windows still have a layer entry, but no visual data.
            if window.get("visible", True):
                for ident in roots:
                    visit(ident, 1.0, [-math.inf, -math.inf, math.inf, math.inf])
        info = [frame.get("screenId"), layers, frame.get("viewportWidth"),
                frame.get("viewportHeight"), aliases.get(frame.get("screenshotResourceId"), frame.get("screenshotResourceId"))]
        frames.append([frame["timestampMs"], items, info])
    meta = [document["header"], document["durationMs"], document.get("events", []), styles, assets, clips]
    return meta, frames, dict(stats)


def patch(ident, previous, current):
    mask, values = 0, []
    for index, (a, b) in enumerate(zip(previous, current)):
        if a != b:
            mask |= 1 << index
            values.append(b)
    return [3, ident, mask, values] if mask else None


def translated(item, dx, dy):
    result = item.copy()
    # item = style, rectangle(4), clip program, layer
    for index in (1, 3):
        result[index] += dx
    for index in (2, 4):
        result[index] += dy
    return result


def diff_items(previous, current, use_transforms):
    old = {n[0]: n[1:] for n in previous}
    new = {n[0]: n[1:] for n in current}
    operations = []
    if use_transforms:
        groups = collections.defaultdict(list)
        for ident in old.keys() & new.keys():
            a, b = old[ident], new[ident]
            dx, dy = b[1] - a[1], b[2] - a[2]
            if (dx or dy) and a[0] == b[0] and a[-1] == b[-1] and a[3] + dx == b[3] and a[4] + dy == b[4]:
                groups[(a[-1], dx, dy)].append(ident)
        for (_, dx, dy), ids in sorted(groups.items()):
            ids.sort()
            if len(ids) < 2:
                continue
            move = [4, ids, number(dx), number(dy)]
            adjusted = {i: translated(old[i], dx, dy) for i in ids}
            residuals = [p for i in ids if (p := patch(i, adjusted[i], new[i]))]
            normal = [patch(i, old[i], new[i]) for i in ids]
            if len(pack([move, *residuals])) < len(pack(normal)):
                operations.append(move)
                old.update(adjusted)
    removed = sorted(old.keys() - new.keys())
    if removed:
        operations.append([2, removed])
    for ident, value in new.items():
        if ident not in old:
            operations.append([1, ident, value])
        elif update := patch(ident, old[ident], value):
            operations.append(update)
    # Add/remove changes the default ordering; explicit order avoids ambiguity.
    old_order = [n[0] for n in previous if n[0] in new] + [i for i in new if i not in old]
    new_order = [n[0] for n in current]
    if old_order != new_order:
        operations.append([5, new_order])
    return operations


def encode(meta, frames, codec="brotli-11", transforms=True, snapshots=False, segment_ms=3000, max_frames=32):
    compressor = codecs()[codec][0]
    segments, records, previous, previous_info = [], [], [], None
    first_ts, last_ts = 0, 0
    stats = collections.Counter()

    def flush():
        if records:
            raw = pack(records)
            segments.append([first_ts, last_ts, len(raw), hashlib.sha256(raw).digest(), compressor(raw)])

    for ts, items, info in frames:
        checkpoint = not records or ts - first_ts >= segment_ms or len(records) >= max_frames
        if checkpoint and records:
            flush()
            records = []
        if checkpoint:
            first_ts = ts
        ops = [[0, items]] if checkpoint or snapshots else diff_items(previous, items, transforms)
        if not checkpoint and len(pack(ops)) > len(pack([[0, items]])):
            ops = [[0, items]]
        for op in ops:
            stats[str(op[0])] += 1
            if op[0] == 4:
                stats["translated_items"] += len(op[1])
        records.append([ts if checkpoint else ts - last_ts, ops, info if checkpoint or info != previous_info else None])
        last_ts, previous, previous_info = ts, items, info
    flush()
    raw_meta = pack(meta)
    result = pack(["VSC1", codec, len(raw_meta), hashlib.sha256(raw_meta).digest(), compressor(raw_meta), segments])
    stats["segments"] = len(segments)
    return result, dict(stats)


def decode(data):
    magic, codec, meta_size, meta_hash, meta_bytes, segments = unpack(data)
    if magic != "VSC1":
        raise ValueError("unsupported visual scene format")
    decompressor = codecs()[codec][1]
    raw_meta = decompressor(meta_bytes)
    if len(raw_meta) != meta_size or hashlib.sha256(raw_meta).digest() != meta_hash:
        raise ValueError("invalid metadata integrity")
    meta, frames = unpack(raw_meta), []
    for first_ts, last_ts, size, digest, compressed in segments:
        raw = decompressor(compressed)
        if len(raw) != size or hashlib.sha256(raw).digest() != digest:
            raise ValueError("invalid segment integrity")
        records = unpack(raw)
        state, order, ts, info = {}, [], 0, None
        if not records or not records[0][1] or records[0][1][0][0] != 0:
            raise ValueError("segment must start with a checkpoint")
        for dt, operations, new_info in records:
            ts += dt
            if new_info is not None:
                info = new_info
            for operation in operations:
                tag = operation[0]
                if tag == 0:
                    state = {n[0]: n[1:] for n in operation[1]}
                    order = [n[0] for n in operation[1]]
                elif tag == 1:
                    state[operation[1]] = operation[2]
                    order.append(operation[1])
                elif tag == 2:
                    for ident in operation[1]:
                        del state[ident]
                        order.remove(ident)
                elif tag == 3:
                    _, ident, mask, values = operation
                    values = iter(values)
                    state[ident] = [next(values) if mask & (1 << i) else v for i, v in enumerate(state[ident])]
                elif tag == 4:
                    _, ids, dx, dy = operation
                    for ident in ids:
                        state[ident] = translated(state[ident], dx, dy)
                elif tag == 5:
                    order = operation[1]
                else:
                    raise ValueError("unknown scene operation")
            if set(order) != set(state) or len(order) != len(state):
                raise ValueError("invalid drawing order")
            frames.append([ts, [[ident, *copy.deepcopy(state[ident])] for ident in order], copy.deepcopy(info)])
        if frames[-1][0] != last_ts or records[0][0] != first_ts:
            raise ValueError("invalid segment timestamps")
    return meta, frames


def bridge(meta, frames):
    """Evaluation only: draw each item through a clip-only parent in ReplayCanvas."""
    header, duration, events, styles, assets, clips = meta
    resources = [{"id": "r" + str(i), "type": "image", "mimeType": a[1], "width": a[2],
                  "height": a[3], "byteSize": len(a[4]), "data": base64.b64encode(a[4]).decode()}
                 for i, a in enumerate(assets)]
    output = []
    for ts, items, info in frames:
        screen, layers, width, height, screenshot = info
        if screenshot:
            raise ValueError("screenshot-base evaluation not yet supported")
        layer_nodes = [[] for _ in layers]
        next_id = 1
        for item in items:
            _, sid, left, top, right, bottom, clip_id, layer = item
            kind, text, resource, background, alpha = styles[sid]
            chain = []
            while clip_id >= 0:
                program = clips[clip_id]
                chain.append(program[1:])
                clip_id = program[0]
            parent_id = None
            for cl, ct, cr, cb in reversed(chain):
                parent = {"id": next_id, "type": "container", "left": cl, "top": ct,
                          "right": cr, "bottom": cb, "children": [next_id + 1], "visibility": "visible", "alpha": 1.0}
                if parent_id is not None:
                    parent["parentId"] = parent_id
                layer_nodes[layer].append(parent)
                parent_id = next_id
                next_id += 1
            node = {"id": next_id, "parentId": parent_id, "type": kind,
                    "left": left, "top": top, "right": right, "bottom": bottom,
                    "alpha": alpha, "visibility": "visible", "children": []}
            for key, value in [("text", text), ("resourceId", resource), ("backgroundColorArgb", background)]:
                if value is not None:
                    node[key] = value
            layer_nodes[layer].append(node)
            next_id += 1
        if layers == [{}]:
            frame = {"type": "full", "timestampMs": ts, "nodes": layer_nodes[0]}
            if screen is not None:
                frame["screenId"] = screen
        else:
            frame = {"type": "scene", "timestampMs": ts,
                     "windows": [{**layer, "nodes": nodes} for layer, nodes in zip(layers, layer_nodes)]}
        output.append(frame)
    return {"format": "android-session-replay", "version": 2, "header": header,
            "frames": output, "events": events, "resources": resources}


def run(root):
    report = []
    available = codecs()
    tested = [c for c in ("gzip-6", "xz-6", "zstd-3", "brotli-11") if c in available]
    for case in json.loads((root / "cases.json").read_text(encoding="utf-8")):
        directory = root / case["name"]
        resolved = json.loads((directory / "resolved.json").read_bytes())
        raw = Path(case["source"]).read_bytes()
        rows = []
        best = None
        best_archive = None
        for variant, prune, transforms, snapshots in [
            ("flat-snapshots", False, False, True),
            ("pruned-snapshots", True, False, True),
            ("pruned-delta", True, False, False),
            ("pruned-transforms", True, True, False),
            ("archive-transforms", True, True, False),
        ]:
            meta, frames, compile_stats = compile_scene(resolved, prune)
            for codec in tested:
                limits = {"segment_ms": 2**63, "max_frames": 2**63} if variant == "archive-transforms" else {}
                encoded, op_stats = encode(meta, frames, codec, transforms, snapshots, **limits)
                actual_meta, actual_frames = decode(encoded)
                assert actual_meta == meta and actual_frames == frames, (case["name"], variant, codec)
                row = {"variant": variant, "codec": codec, "bytes": len(encoded), **compile_stats,
                       "operations": op_stats, "asset_bytes": sum(len(a[4]) for a in meta[4]), "assets": len(meta[4])}
                rows.append(row)
                if variant == "pruned-transforms" and (best is None or len(encoded) < len(best[0])):
                    best = encoded, actual_meta, actual_frames, row
                if variant == "archive-transforms" and (best_archive is None or len(encoded) < len(best_archive[0])):
                    best_archive = encoded, row
        data, meta, frames, chosen = best
        (directory / "recording.vscene").write_bytes(data)
        (directory / "archive.vscene").write_bytes(best_archive[0])
        (directory / "bridge.replay").write_bytes(compact(bridge(meta, frames)))
        (directory / "decoded-scene.json").write_bytes(compact({
            "header": meta[0], "durationMs": meta[1], "events": meta[2], "styles": meta[3],
            "clips": meta[5], "asset_manifest": [[a[0].hex(), *a[1:4], len(a[4])] for a in meta[4]], "frames": frames,
        }))
        entry = {"name": case["name"], "source": case["source"],
                 "source_sha256": hashlib.sha256(raw).hexdigest(), "original_bytes": len(raw),
                 "duration_ms": resolved["durationMs"], "frames": len(frames), "provenance": case.get("provenance"),
                 "current_protobuf_bytes": (directory / "baseline-current.replay.pb").stat().st_size,
                 "baseline": {c: len(available[c][0](raw)) for c in tested}, "rows": rows, "selected": chosen,
                 "archive": best_archive[1]}
        report.append(entry)
        print(case["name"], len(raw), "->", chosen["bytes"], chosen["codec"], "assets", chosen["assets"], "moves", chosen["operations"].get("4", 0))
    (root / "size-results.json").write_text(json.dumps(report, indent=2), encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path("build/visual-prototype"))
    parser.add_argument("--decode", type=Path, help="Decode a standalone VSC1 package")
    parser.add_argument("--bridge-output", type=Path, help="Write renderer evaluation JSON without overwriting")
    args = parser.parse_args()
    if args.decode:
        if not args.bridge_output:
            parser.error("--decode requires --bridge-output")
        with args.bridge_output.open("xb") as output:
            output.write(compact(bridge(*decode(args.decode.read_bytes()))))
    else:
        run(args.root)
