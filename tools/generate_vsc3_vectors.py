#!/usr/bin/env python3
"""Build VSC3 test fixtures using struct, zlib and Python cryptography."""

import argparse
import hashlib
import json
from pathlib import Path
from struct import pack
import zlib

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF


ROOT = Path(__file__).resolve().parents[1]
FORMAT = Path("AndroidSessionReplay/replay-format/src/test/resources/vsc3")
CRYPTO = Path("AndroidSessionReplay/replay-crypto/src/test/resources/vsc3")
ACCESS_KEY = bytes(range(32))
BOUNDS = (0, 0, 64, 48)
CLIPS = [(0, 0, 40, 30), (2, 3, 30, 24)]


def string(value):
    encoded = value.encode("utf-8")
    return pack(">I", len(encoded)) + encoded


def element(identity, bounds, alpha, clips, paint):
    return (pack(">Q5fB", identity, *bounds, alpha, len(clips))
            + b"".join(pack(">4f", *clip) for clip in clips) + paint)


def window(identity, generation, elements):
    return pack(">QQ4fI", identity, generation, *BOUNDS, len(elements)) + b"".join(elements)


def scene(*windows):
    return pack(">III", 64, 48, len(windows)) + b"".join(windows)


def text(value):
    return b"\x02" + string(value) + pack(">I3fBB", 0xFF112233, 12.5, 9.75, -0.25, 1, 0)


def fill(color):
    return pack(">BI", 1, color)


def image(locator):
    return pack(">BQ", 3, locator)


def chunk(tag, data):
    return pack(">I", len(data)) + tag + data + pack(">I", zlib.crc32(tag + data))


PNG = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", pack(">IIBBBBB", 1, 1, 8, 6, 0, 0, 0))
       + chunk(b"IDAT", zlib.compress(bytes.fromhex("00 10 80 ff 80"), 6)) + chunk(b"IEND", b""))


class File:
    def __init__(self, salt=None, legacy=False, revision=1):
        self.legacy = legacy
        self.aead = None
        self.salt = salt
        self.blocks = []
        self.commits = []
        self.header = b"ASRVSC3\n" if legacy else b"ASRVSC3" + bytes([revision])
        if salt is not None:
            self.header = f"VSC3ENC{revision}".encode("ascii") + salt
            file_key = HKDF(algorithm=hashes.SHA256(), length=32, salt=salt,
                            info=b"ASR VSC3 AES-256-GCM file key").derive(ACCESS_KEY)
            self.aead = AESGCM(file_key)
        self.bytes = bytearray(self.header)
        if self.aead is not None:
            self.bytes += self.aead.encrypt(pack(">IQ", 0, 0), b"", self.header)

    def block(self, kind, body):
        offset = len(self.bytes)
        self.blocks.append([offset, kind])
        codec = 0
        stored = body
        if kind in (2, 3, 7, 8):
            compressed = zlib.compress(body, 6)
            if len(compressed) < len(body):
                stored, codec = compressed, 1
        framing = pack(">BBII", kind, codec, len(body), len(stored))
        crc = zlib.crc32(framing + stored)
        if self.aead is None:
            self.bytes += framing + pack(">I", crc) + stored
        else:
            framing += b"\0" * 4
            aad = self.header + pack(">Q", offset) + framing
            self.bytes += framing + self.aead.encrypt(pack(">IQ", 1, offset), b"", aad)
            self.bytes += self.aead.encrypt(pack(">IQ", 2, offset), stored, aad)
        return crc

    def transaction(self, timestamp, *records):
        start = len(self.bytes)
        checksums = b"".join(pack(">I", self.block(kind, body)) for kind, body in records)
        marker = len(self.bytes)
        sequence = len(self.commits) + 1
        self.block(5, pack(">QQQI", sequence, timestamp, start, zlib.crc32(checksums)))
        self.commits.append([sequence, timestamp, start, marker, len(self.bytes)])
        return timestamp, sequence, start

    def visual(self, timestamp, data, delta=False):
        limit = 1024 * 1024
        parts = [data[i:i + limit] for i in range(0, len(data), limit)]
        kind = 7 if delta else 2
        return self.transaction(timestamp, *[(kind, part) for part in parts[:-1]], (kind + 1, parts[-1]))

    def index(self, level, entries):
        offset = len(self.bytes)
        self.block(9, pack(">BB", level, len(entries)) + b"".join(pack(">QQQ", *entry) for entry in entries))
        return (*entries[0][:2], offset)

    def finish(self, checkpoint=0, root=0, reason=1):
        sequence, timestamp, _, marker, _ = self.commits[-1] if self.commits else (0, 0, 0, 0, 0)
        offsets = b"" if self.legacy else pack(">QQ", checkpoint, root)
        self.block(6, pack(">QQQ", sequence, timestamp, marker) + offsets + pack(">B", reason))


def indexed(file):
    title = element(12, (8, 6, 32, 18), 0.5, CLIPS, text("图 A"))
    bg = element(11, (4, 5, 20, 15), 0.75, CLIPS, fill(0xC0ABCDEF))
    mask = element(14, (40, 4, 58, 18), 1, [], b"\x04")
    pending = element(13, (24, 24, 40, 40), 1, [], image(0))
    overlay = element(21, BOUNDS, 0.25, [], fill(0x80000000))
    anchors = [file.visual(0, scene(window(7, 3, [bg, title, pending, mask]), window(8, 1, [overlay])))]

    resource = len(file.bytes)
    bound = element(13, (24, 24, 40, 40), 1, [], image(resource))
    moved_bg = element(11, (5.25, 4.5, 21.25, 14.5), 0.75, [(1.25, -0.5, 41.25, 29.5), CLIPS[1]], fill(0xC0ABCDEF))
    moved_title = element(12, (9.25, 5.5, 33.25, 17.5), 0.5, [CLIPS[0], (3.25, 2.5, 31.25, 23.5)], text("图 A"))
    two_windows = pack(">BIII", 1, 64, 48, 2)
    movement = (two_windows + pack(">QQB4fBI2fQQQQI", 7, 3, 1, *BOUNDS, 0, 2, 1.25, -0.5, 11, 1, 12, 2, 1)
                + bound + pack(">QQB", 8, 1, 0))
    file.transaction(125, (1, PNG), (8, movement))
    file.transaction(125, (4, string("触摸") + string('{"x":1.25}')))

    new_overlay = element(22, BOUNDS, 0.25, [], fill(0x800000FF))
    order = (two_windows + pack(">QQB4fBIQII", 8, 2, 1, *BOUNDS, 1, 1, 22, 0, 1) + new_overlay
             + pack(">QQB4fBI3QII", 7, 3, 1, *BOUNDS, 1, 3, 13, 12, 11, 0, 0))
    file.visual(200, order, delta=True)
    file.visual(201, b"\0", delta=True)
    final = scene(window(8, 2, [new_overlay]), window(7, 3, [bound, moved_title, moved_bg]))
    if file.legacy:
        file.finish()
        return file
    for step in range(1, 8):
        anchors.append(file.visual(step * 3001, final))
    first = file.index(0, anchors)
    last = file.visual(8 * 3001, final)
    tail = file.index(0, [last])
    root = file.index(1, [first, tail])
    file.finish(last[2], root[2])
    return file


def fragments():
    file = File()
    first = file.visual(0, scene(window(7, 1, [])))
    big = [element(i, BOUNDS, 1, [], text("A" * 65536)) for i in range(1, 18)]
    second = file.visual(3001, scene(window(7, 1, big)))
    updates = [element(i, BOUNDS, 1, [], text("B" * 65536)) for i in range(1, 18)]
    delta = pack(">BIIIQQB4fBII", 1, 64, 48, 1, 7, 1, 1, *BOUNDS, 0, 0, len(updates))
    file.visual(3200, delta + b"".join(updates), delta=True)
    root = file.index(0, [first, second])
    file.finish(second[2], root[2])
    return file


def minimal_indexed():
    file = File()
    entry = file.visual(3, pack(">III", 0x11223344, 0x55667788, 0))
    root = file.index(0, [entry])
    file.finish(entry[2], root[2], reason=2)
    return file


def dormant_image(file):
    offset = len(file.bytes)
    original = element(11, BOUNDS, 1, [], image(offset))
    first = file.transaction(0, (1, PNG), (3, scene(window(7, 1, [original]))))
    window_patch = pack(">BIIIQQB4fB", 1, 64, 48, 1, 7, 1, 1, *BOUNDS, 1)
    empty = window_patch + pack(">III", 0, 0, 0)
    file.visual(100, empty, delta=True)
    returned = element(12, BOUNDS, 1, [], image(offset))
    file.visual(200, window_patch + pack(">IQII", 1, 12, 0, 1) + returned, delta=True)
    file.visual(300, empty, delta=True)
    last = file.visual(3001, scene(window(7, 1, [returned])))
    root = file.index(0, [first, last])
    file.finish(last[2], root[2])
    return file


def invalid(kind):
    file = File(bytes(range(64, 96)) if kind == "malformed-authenticated" else None)
    file.visual(0, scene(window(7, 1, [])))
    if kind == "missing-resource":
        file.visual(3001, scene(window(7, 1, [element(1, BOUNDS, 1, [], image(1))])))
    elif kind == "unknown-operation":
        file.visual(200, b"\x7f", delta=True)
    elif kind == "oversized-scene":
        elements = [element(i, BOUNDS, 1, [], text("A" * 65536)) for i in range(1, 64)]
        elements.append(element(64, BOUNDS, 1, [], text("A" * 62161)))
        payload = scene(window(7, 1, elements))
        assert len(payload) == 4 * 1024 * 1024 + 1
        file.visual(3001, payload)
    else:
        file.transaction(200, (4, b"\0\0"))
    return file


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="Compare against checked-in fixtures")
    args = parser.parse_args()
    manifest = {"accessKeyHex": ACCESS_KEY.hex(), "pngSha256": hashlib.sha256(PNG).hexdigest(), "files": {}}
    vectors = {
        FORMAT / "minimal-indexed.vsc3": minimal_indexed(),
        FORMAT / "indexed.vsc3": indexed(File()),
        FORMAT / "preview.vsc3": indexed(File(legacy=True)),
        FORMAT / "fragmented.vsc3": fragments(),
        FORMAT / "missing-resource.vsc3": invalid("missing-resource"),
        FORMAT / "unknown-operation.vsc3": invalid("unknown-operation"),
        FORMAT / "oversized-scene.vsc3": invalid("oversized-scene"),
        FORMAT / "dormant-image.vsc3": dormant_image(File(revision=2)),
        CRYPTO / "indexed.vsc3.enc": indexed(File(bytes(range(32, 64)))),
        CRYPTO / "malformed-authenticated.vsc3.enc": invalid("malformed-authenticated"),
        CRYPTO / "dormant-image.vsc3.enc": dormant_image(File(bytes(range(96, 128)), revision=2)),
    }
    for path, file in vectors.items():
        manifest["files"][path.name] = {
            "path": path.as_posix(), "sha256": hashlib.sha256(file.bytes).hexdigest(),
            "saltHex": file.salt.hex() if file.salt is not None else None,
            "blocksOffsetAndType": file.blocks,
            "commitsSequenceTimeStartMarkerEnd": file.commits,
        }
    data = {path: file.bytes for path, file in vectors.items()}
    data[Path("docs/vsc3-golden-vectors.json")] = (json.dumps(manifest, separators=(",", ":"), indent=2) + "\n").encode("utf-8")
    for path, contents in data.items():
        target = ROOT / path
        if args.check:
            if target.read_bytes() != contents:
                raise SystemExit(f"Fixture differs: {path}")
        else:
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(contents)
    print(f"{'Verified' if args.check else 'Generated'} {len(vectors)} VSC3 vectors")


if __name__ == "__main__":
    main()
