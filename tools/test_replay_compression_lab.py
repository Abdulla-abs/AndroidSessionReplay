import hashlib
import json
import lzma
import random
import unittest
from pathlib import Path

import replay_compression_lab as lab


class CompressionRoundTripTest(unittest.TestCase):
    def check_document(self, doc):
        expected = lab.compact(doc)
        self.assertEqual(expected, lab.compact(lab.schema_unpack(lab.schema_pack(doc))))
        self.assertEqual(expected, lab.compact(lab.delta_unpack(lab.delta_pack(doc))))
        for name, body in (("schema", lab.schema_pack(doc)), ("delta", lab.delta_pack(doc)),
                           ("delta-schema", lab.schema_pack(lab.delta_pack(doc)))):
            envelope = {"version": 1, "transform": name, "body": body,
                        "canonical_sha256": hashlib.sha256(expected).hexdigest()}
            packed = lab.MAGIC + lzma.compress(lab.compact(envelope))
            self.assertEqual(expected, lab.restore_bytes(packed))

    def test_existing_json_recordings(self):
        root = Path(__file__).resolve().parents[1]
        paths = list((root / "SessionReplayPlayer/shared/src/commonTest/resources/fixtures").rglob("*.replay"))
        paths += list((root / "pulled-replays").glob("*.replay"))
        paths += list((root / "AndroidSessionReplay/session-replay-legacy-smoke/pulled-replays").glob("*.replay"))
        self.assertGreater(len(paths), 10)
        for path in paths:
            with self.subTest(path=path):
                self.check_document(json.loads(path.read_bytes()))

    def test_deletion_null_types_and_reordering(self):
        self.check_document({"frames": [
            {"nodes": [{"id": 1, "text": "汉字", "parent": 2}, {"id": 2}], "v": 1},
            {"nodes": [{"id": 2}, {"id": 1, "text": None}], "v": 1.0},
            {"nodes": [], "v": False}, {"nodes": [1, "1", None], "v": -0.0},
            {"nodes": [1, "1", None], "v": 0.0}, {}], "unknown": {"$": [0, []]}})

    def test_checkpoint_and_random_changes(self):
        rng = random.Random(417)
        frames = [{"nodes": [{"id": i, "x": rng.randrange(100), "text": "same"}
                              for i in range(12)], "timestampMs": t} for t in range(100)]
        self.check_document({"frames": frames, "events": [], "resources": []})
        packed = lab.delta_pack({"frames": frames})
        for index in (0, 32, 64, 96):
            self.assertEqual(0, packed["frames"][index][0])

    def test_patch_does_not_mutate_previous_frame(self):
        old = {"a": [1, {"b": None}], "c": True}
        new = {"a": [1, {"b": "value"}]}
        before = lab.compact(old)
        self.assertEqual(new, lab.apply_diff(old, lab.diff(old, new)))
        self.assertEqual(before, lab.compact(old))

    def test_archive_rejects_wrong_hash_and_corruption(self):
        data = {"version": 1, "transform": "schema", "canonical_sha256": "wrong",
                "body": lab.schema_pack({"frames": []})}
        with self.assertRaises(ValueError):
            lab.restore_bytes(lab.MAGIC + lzma.compress(lab.compact(data)))
        with self.assertRaises(lzma.LZMAError):
            lab.restore_bytes(lzma.compress(b"recording")[:-8])

    def test_byte_exact_binary_and_duplicate_keys(self):
        original = bytes(range(256)) * 12
        self.assertEqual(original, lab.restore_bytes(lzma.compress(original)))
        with self.assertRaises(ValueError):
            json.loads('{"a":1,"a":2}', object_pairs_hook=lab.unique_object)


if __name__ == "__main__":
    unittest.main()
