"""Research-only, full-snapshot JSON transforms. Not a runtime/player format.

Compare exact node interning and property change tracks over a complete session.
Every transform must reconstruct canonical input JSON before measuring codecs.
No frames, events, resources or numeric precision are intentionally discarded.
"""
import argparse
import copy
import hashlib
import json
from pathlib import Path

from replay_compression_lab import codecs, compact, schema_pack, schema_unpack, timed


def validate(document):
    for frame in document["frames"]:
        if frame.get("type") != "full" or "nodes" not in frame:
            raise ValueError("probe requires full snapshots only")
        ids = [node["id"] for node in frame["nodes"]]
        if len(ids) != len(set(ids)):
            raise ValueError("duplicate node id in frame")


def pool_pack(document):
    body = copy.deepcopy(document)
    pool, lookup = [], {}
    for frame in body["frames"]:
        refs = []
        for node in frame["nodes"]:
            key = compact(node)
            if key not in lookup:
                lookup[key] = len(pool)
                pool.append(node)
            refs.append(lookup[key])
        frame["nodes"] = refs
    return [body, pool]


def pool_unpack(data):
    body, pool = copy.deepcopy(data)
    for frame in body["frames"]:
        frame["nodes"] = [copy.deepcopy(pool[i]) for i in frame["nodes"]]
    return body


def tracks_pack(document):
    body = copy.deepcopy(document)
    previous, tracks = {}, {}
    for index, frame in enumerate(body["frames"]):
        ids = []
        for node in frame["nodes"]:
            ident = node["id"]
            ids.append(ident)
            old = previous.get(ident, {})
            for key in sorted(old.keys() | node.keys()):
                if key not in old or key not in node or compact(old[key]) != compact(node[key]):
                    change = [index, node[key]] if key in node else [index]
                    tracks.setdefault((ident, key), []).append(change)
            previous[ident] = node
        frame["nodes"] = ids
    return [body, [[ident, key, values] for (ident, key), values in tracks.items()]]


def tracks_unpack(data):
    body, tracks = copy.deepcopy(data)
    updates = {}
    for ident, key, values in tracks:
        for change in values:
            updates.setdefault(change[0], []).append((ident, key, change[1:]))
    state = {}
    for index, frame in enumerate(body["frames"]):
        for ident, key, value in updates.get(index, []):
            node = state.setdefault(ident, {})
            if value:
                node[key] = value[0]
            else:
                node.pop(key, None)
        frame["nodes"] = [copy.deepcopy(state[ident]) for ident in frame["nodes"]]
    return body


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("inputs", type=Path, nargs="+")
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    files = []
    for path in args.inputs:
        raw = path.read_bytes()
        doc = json.loads(raw)
        validate(doc)
        canonical = compact(doc)
        rows = []
        transforms = {"node-pool": (pool_pack, pool_unpack),
                      "property-tracks": (tracks_pack, tracks_unpack)}
        for name, (pack, unpack) in transforms.items():
            packed, pack_ms = timed(pack, doc, 3)
            restored, unpack_ms = timed(unpack, packed, 3)
            assert compact(restored) == canonical
            for use_schema in (False, True):
                body = schema_pack(packed) if use_schema else packed
                envelope = {"probe_version": 1, "transform": name, "schema": use_schema,
                            "canonical_sha256": hashlib.sha256(canonical).hexdigest(), "body": body}
                encoded = compact(envelope)
                decoded = json.loads(encoded)
                recovered = schema_unpack(decoded["body"]) if use_schema else decoded["body"]
                assert compact(unpack(recovered)) == canonical
                for codec, (compress, decompress) in codecs().items():
                    compressed, encode_ms = timed(compress, encoded, 3)
                    assert decompress(compressed) == encoded
                    rows.append({"transform": name + ("+schema" if use_schema else ""),
                                 "codec": codec, "uncompressed_bytes": len(encoded),
                                 "compressed_bytes": len(compressed), "transform_ms": pack_ms,
                                 "restore_ms": unpack_ms, "compress_ms": encode_ms})
        files.append({"source": str(path), "source_bytes": len(raw),
                      "canonical_sha256": hashlib.sha256(canonical).hexdigest(), "rows": rows})
        best = min(rows, key=lambda row: row["compressed_bytes"])
        print(path.name, best)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps({"files": files}, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
