import copy
import unittest

import visual_scene_prototype as v
from prepare_visual_prototype import resource_diagnostic


class VisualSceneCodecTest(unittest.TestCase):
    def document(self):
        d = resource_diagnostic()
        d["durationMs"] = 3700
        return d

    def test_resources_clip_alpha_and_exact_round_trip(self):
        meta, frames, stats = v.compile_scene(self.document())
        self.assertEqual(1, len(meta[4]))
        self.assertEqual(36, stats["removed_structural_items"])
        image_styles = [s for s in meta[3] if s[0] == "image"]
        self.assertEqual({"r0"}, {s[2] for s in image_styles})
        self.assertEqual({0.5}, {s[4] for s in image_styles})
        for codec in ("gzip-6", "xz-6"):
            data, _ = v.encode(meta, frames, codec)
            self.assertEqual((meta, frames), v.decode(data))
        self.assertTrue(meta[5])

    def test_translations_reorder_deletion_and_new_style(self):
        meta, frames, _ = v.compile_scene(self.document())
        frames[2][1].reverse()
        frames[3][1] = frames[3][1][1:]
        frames[4][1][0][1] = len(meta[3])
        meta[3].append(["text", "changed", None, None, 1])
        before = copy.deepcopy(frames)
        data, stats = v.encode(meta, frames, "gzip-6")
        self.assertGreater(stats.get("4", 0), 0)
        self.assertEqual((meta, frames), v.decode(data))
        self.assertEqual(before, frames)

    def test_each_segment_decodes_without_previous_state(self):
        meta, frames, _ = v.compile_scene(self.document())
        data, _ = v.encode(meta, frames, "gzip-6")
        archive = v.unpack(data)
        self.assertGreater(len(archive[-1]), 1)
        for segment in archive[-1]:
            standalone = [*archive[:-1], [segment]]
            restored_meta, restored = v.decode(v.pack(standalone))
            self.assertEqual(meta, restored_meta)
            self.assertEqual([f for f in frames if segment[0] <= f[0] <= segment[1]], restored)

    def test_corrupt_segment_is_rejected(self):
        meta, frames, _ = v.compile_scene(self.document())
        data, _ = v.encode(meta, frames, "gzip-6")
        archive = v.unpack(data)
        archive[-1][0][3] = b"wrong hash"
        with self.assertRaisesRegex(ValueError, "integrity"):
            v.decode(v.pack(archive))

    def test_hidden_parent_and_empty_clip_remove_subtree(self):
        d = self.document()
        d["frames"][0]["nodes"][1]["visibility"] = "gone"
        d["frames"][1]["nodes"][1]["bottom"] = 40
        _, frames, _ = v.compile_scene(d)
        self.assertEqual([], frames[0][1])
        self.assertEqual([], frames[1][1])


if __name__ == "__main__":
    unittest.main()
