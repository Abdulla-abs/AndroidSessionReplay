"""Offline lossless compression experiments; never modifies input recordings.

benchmark INPUT... --out DIR writes measurements, byte-exact .xz archives and
experimental .srpack archives. restore ARCHIVE OUTPUT restores either archive.
JSON transforms preserve data, including nulls, numeric types and frame order,
but normalize whitespace/key order. .srpack is NOT a player wire format.
"""
import argparse
import bz2
import copy
import gzip
import hashlib
import json
import lzma
import platform
import statistics
import time
from pathlib import Path


MAGIC = b"SRLAB1\n"


def compact(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"),
                      sort_keys=True, allow_nan=False).encode("utf-8")


def schema_pack(value):
    schemas, indices = [], {}

    def visit(item):
        if isinstance(item, dict):
            keys = tuple(sorted(item))
            if keys not in indices:
                indices[keys] = len(schemas)
                schemas.append(keys)
            return [indices[keys], [visit(item[k]) for k in keys]]
        if isinstance(item, list):
            return [-1, [visit(v) for v in item]]
        return item

    body = visit(value)
    return [schemas, body]


def schema_unpack(packed):
    schemas, body = packed

    def visit(item):
        if not isinstance(item, list):
            return item
        tag, values = item
        values = [visit(v) for v in values]
        return values if tag == -1 else dict(zip(schemas[tag], values, strict=True))

    return visit(body)


def diff(old, new, path=()):
    if type(old) is type(new) and compact(old) == compact(new):
        return []
    if isinstance(old, dict) and isinstance(new, dict):
        ops = [["d", list(path + (k,))] for k in sorted(old.keys() - new.keys())]
        for key in sorted(new):
            target = path + (key,)
            ops += diff(old[key], new[key], target) if key in old else [["s", list(target), new[key]]]
        return ops
    if isinstance(old, list) and isinstance(new, list) and len(old) == len(new):
        return [op for i, (a, b) in enumerate(zip(old, new)) for op in diff(a, b, path + (i,))]
    return [["s", list(path), new]]


def apply_diff(old, ops):
    result = copy.deepcopy(old)
    for op in ops:
        kind, path = op[:2]
        if not path:
            result = copy.deepcopy(op[2])
            continue
        parent = result
        for key in path[:-1]:
            parent = parent[key]
        if kind == "d":
            del parent[path[-1]]
        else:
            parent[path[-1]] = copy.deepcopy(op[2])
    return result


def delta_pack(document):
    result = copy.deepcopy(document)
    encoded, previous = [], None
    for i, frame in enumerate(document.get("frames", [])):
        entry = [0, frame]
        if previous is not None and i % 32:
            candidate = [1, diff(previous, frame)]
            if len(compact(candidate)) < len(compact(entry)):
                entry = candidate
        encoded.append(entry)
        previous = frame
    if "frames" in document:
        result["frames"] = encoded
    return result


def delta_unpack(document):
    result = copy.deepcopy(document)
    frames, previous = [], None
    for tag, value in document.get("frames", []):
        previous = value if tag == 0 else apply_diff(previous, value)
        frames.append(previous)
    if "frames" in document:
        result["frames"] = frames
    return result


def codecs():
    result = {
        "gzip-6": (lambda b: gzip.compress(b, compresslevel=6, mtime=0), gzip.decompress),
        "gzip-9": (lambda b: gzip.compress(b, compresslevel=9, mtime=0), gzip.decompress),
        "bz2-9": (bz2.compress, bz2.decompress),
        "xz-6": (lzma.compress, lzma.decompress),
    }
    try:
        import brotli
        for level in (5, 11):
            result[f"brotli-{level}"] = (lambda b, q=level: brotli.compress(b, quality=q), brotli.decompress)
    except ImportError:
        pass
    try:
        import zstandard as zstd
        for level in (3, 9, 19):
            result[f"zstd-{level}"] = (zstd.ZstdCompressor(level=level).compress,
                                      zstd.ZstdDecompressor().decompress)
    except ImportError:
        pass
    return result


def timed(fn, arg, repeats):
    times = []
    for _ in range(repeats):
        start = time.perf_counter_ns()
        result = fn(arg)
        times.append((time.perf_counter_ns() - start) / 1e6)
    return result, round(statistics.median(times), 3)


def restore_bytes(data):
    if not data.startswith(MAGIC):
        return lzma.decompress(data)
    envelope = json.loads(lzma.decompress(data[len(MAGIC):]))
    if envelope["version"] != 1:
        raise ValueError("unsupported archive version")
    if envelope["transform"] not in ("schema", "delta", "delta-schema"):
        raise ValueError("unsupported transform")
    value = envelope["body"]
    if envelope["transform"] in ("schema", "delta-schema"):
        value = schema_unpack(value)
    if envelope["transform"] in ("delta", "delta-schema"):
        value = delta_unpack(value)
    restored = compact(value)
    if hashlib.sha256(restored).hexdigest() != envelope["canonical_sha256"]:
        raise ValueError("restored JSON hash mismatch")
    return restored


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("duplicate JSON key")
        result[key] = value
    return result


def benchmark(paths, out, repeats):
    out.mkdir(parents=True, exist_ok=True)
    report = {"python": platform.python_version(), "platform": platform.platform(),
              "repeats": repeats, "codecs": list(codecs()), "files": []}
    for source in paths:
        raw = source.read_bytes()
        identity = hashlib.sha256(str(source.resolve()).encode()).hexdigest()[:8]
        prefix = out / (source.name + "." + identity)
        archive = lzma.compress(raw)
        assert restore_bytes(archive) == raw
        Path(str(prefix) + ".xz").write_bytes(archive)
        variants = {"original": raw}
        info = {"source": str(source), "source_sha256": hashlib.sha256(raw).hexdigest(),
                "original_bytes": len(raw), "rows": [], "archives": {"byte_exact": str(prefix) + ".xz"}}
        try:
            doc = json.loads(raw, object_pairs_hook=unique_object)
            if not isinstance(doc, dict) or not isinstance(doc.get("frames"), list):
                raise ValueError("not a replay document")
            canonical = compact(doc)
            variants["compact-json"] = canonical
            info["sections_bytes"] = {k: len(compact(v)) for k, v in doc.items()}
            info["frame_count"] = len(doc["frames"])
            info["event_count"] = len(doc.get("events", []))
            info["resource_count"] = len(doc.get("resources", []))
            transformed = {"schema": schema_pack(doc), "delta": delta_pack(doc),
                           "delta-schema": schema_pack(delta_pack(doc))}
            for name, body in transformed.items():
                envelope = {"version": 1, "transform": name, "body": body,
                            "canonical_sha256": hashlib.sha256(canonical).hexdigest()}
                variants[name] = compact(envelope)
                packed = MAGIC + lzma.compress(variants[name])
                assert restore_bytes(packed) == canonical
                target = str(prefix) + "." + name + ".srpack"
                Path(target).write_bytes(packed)
                info["archives"][name] = {"path": target, "bytes": len(packed)}
            # Independent gzip members approximate reset-window cost only.
            # They do not include ASRP protobuf framing/index overhead.
            for size in (4096, 16384, 65536, 262144):
                packed = b"".join(gzip.compress(canonical[i:i + size], mtime=0)
                                  for i in range(0, len(canonical), size))
                assert gzip.decompress(packed) == canonical
                info.setdefault("gzip_block_bytes", {})[str(size)] = len(packed)
        except (UnicodeDecodeError, ValueError) as error:
            info["json_transform_skipped"] = str(error)
        for variant, data in variants.items():
            for name, (encode, decode) in codecs().items():
                packed, encode_ms = timed(encode, data, repeats)
                restored, decode_ms = timed(decode, packed, repeats)
                assert restored == data
                info["rows"].append({"transform": variant, "codec": name,
                                     "input_bytes": len(data), "compressed_bytes": len(packed),
                                     "saved_percent": round(100 * (1 - len(packed) / len(raw)), 2),
                                     "encode_ms": encode_ms, "decode_ms": decode_ms})
        report["files"].append(info)
        best = min(info["rows"], key=lambda r: r["compressed_bytes"])
        print(f"{source.name}: {len(raw)} -> {best['compressed_bytes']} bytes "
              f"({best['transform']} + {best['codec']})")
    (out / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    bench = commands.add_parser("benchmark")
    bench.add_argument("inputs", type=Path, nargs="+")
    bench.add_argument("--out", type=Path, required=True)
    bench.add_argument("--repeats", type=int, default=3)
    restore = commands.add_parser("restore")
    restore.add_argument("archive", type=Path)
    restore.add_argument("output", type=Path)
    args = parser.parse_args()
    if args.command == "benchmark":
        if args.repeats < 1:
            parser.error("--repeats must be positive")
        benchmark(args.inputs, args.out, args.repeats)
    else:
        data = restore_bytes(args.archive.read_bytes())
        with args.output.open("xb") as stream:
            stream.write(data)


if __name__ == "__main__":
    main()
