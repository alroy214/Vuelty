import copy
import unittest
from types import SimpleNamespace
import xml.etree.ElementTree as ET

import vuelty_signed_standalone_acceptance as acceptance


class AcceptanceGuards(unittest.TestCase):
    def pair(self):
        return SimpleNamespace(baseline_build=10, target_build=11, baseline_sha256="1" * 64,
            target_sha256="2" * 64, target_source="3" * 40)

    def test_exact_increasing_pair_has_no_hardcoded_future_version(self):
        args = self.pair()
        acceptance.require_pair(args)
        for field, value in (("target_build", 10), ("target_source", "main"),
                             ("target_sha256", "1" * 64), ("target_sha256", acceptance.ENGINE_SHA),
                             ("baseline_sha256", "x" * 64)):
            bad = self.pair()
            setattr(bad, field, value)
            with self.assertRaises(ValueError):
                acceptance.require_pair(bad)

    def engine_feed(self):
        return [{"tag_name": acceptance.ENGINE_TAG, "draft": False, "prerelease": True,
            "target_commitish": acceptance.ENGINE_SOURCE, "assets": [
                {"name": name, "digest": "sha256:" + digest, "size": size,
                 "browser_download_url": acceptance.ORIGIN + acceptance.ENGINE_TAG + "/" + name}
                for name, digest, size in ((acceptance.ENGINE_NAME, acceptance.ENGINE_SHA, acceptance.ENGINE_BYTES),
                    ("engine-release-manifest.json", acceptance.ENGINE_MANIFEST_SHA, 1500))]}]

    def test_public_engine_exact_receipt_denies_changed_source_digest_size_origin(self):
        good = self.engine_feed()
        acceptance.check_engine_release(good)
        for field, value in (("target_commitish", "a" * 40), ("draft", True), ("prerelease", False)):
            bad = copy.deepcopy(good)
            bad[0][field] = value
            with self.assertRaises(ValueError):
                acceptance.check_engine_release(bad)
        for field, value in (("digest", "sha256:" + "0" * 64), ("size", acceptance.ENGINE_BYTES - 1),
                             ("browser_download_url", "https://example.invalid/engine.apk")):
            bad = copy.deepcopy(good)
            bad[0]["assets"][0][field] = value
            with self.assertRaises(ValueError):
                acceptance.check_engine_release(bad)
        with self.assertRaises(ValueError):
            acceptance.check_engine_release(good + copy.deepcopy(good))

    def test_checkbox_never_chooses_unrelated_or_ambiguous_control(self):
        def root(own, other=""):
            return ET.fromstring('<hierarchy><node>' + own + '</node><node>' + other + '</node></hierarchy>')
        start = '<node package="com.vuelty.travel.preview" '
        label = start + 'text="' + acceptance.CHOICE + '"/>'
        check = start + 'checkable="true" checked="false" enabled="true"/>'
        self.assertIsNotNone(acceptance.exact_checkbox(root(label + check, check)))
        self.assertIsNone(acceptance.exact_checkbox(root(label, check)))
        self.assertIsNone(acceptance.exact_checkbox(root(label + check + check)))
        self.assertIsNone(acceptance.exact_checkbox(root(check)))


if __name__ == "__main__":
    unittest.main()
