import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

import vuelty_signed_online_guide_acceptance as guide


def root(*labels, package=guide.ui.PACKAGE):
    result = ET.Element("hierarchy")
    for label in labels:
        ET.SubElement(result, "node", {"package": package, "text": label})
    return result


class SignedGuideGuards(unittest.TestCase):
    def test_exact_result_requires_matching_header_and_unique_app_city(self):
        self.assertEqual(guide.guide_state(root(guide.INTRO, guide.CONSENT)), "CONSENT_PENDING")
        self.assertEqual(guide.guide_state(root(guide.RESULT)), "PARTIAL_RESULT")
        self.assertEqual(guide.guide_state(root(guide.RESULT, guide.CITY, guide.CITY)), "PARTIAL_RESULT")
        self.assertEqual(guide.guide_state(root(guide.CITY)), "OTHER")
        self.assertEqual(guide.guide_state(root(guide.RESULT, guide.CITY, package="android")), "OTHER")
        self.assertIsNone(guide.observe_result(root(guide.RESULT)))
        self.assertTrue(guide.observe_result(root(guide.RESULT, guide.CITY)))
        for label in (guide.UNAVAILABLE, guide.NO_DESTINATION):
            with self.assertRaisesRegex(AssertionError, "Guide terminal UI"):
                guide.observe_result(root(guide.RESULT, guide.CITY, label))
        with self.assertRaises(ValueError):
            guide.require_pending(root(guide.INTRO, guide.CONSENT, guide.RESULT, guide.CITY))

    def test_withheld_and_dismiss_only_open_card_and_back_not_search(self):
        pending = root(guide.INTRO, guide.CONSENT)
        def wait_pending(label, predicate, timeout=40):
            return predicate(pending)
        with patch.object(guide, "open_ask"), patch.object(guide.ui, "search_scroll", return_value="open-node") as scroll, patch.object(guide.ui, "tap") as tap, patch.object(guide.ui, "wait", side_effect=wait_pending), patch.object(guide.ui, "snapshot", return_value=pending):
            guide.open_pending_guide(1080, 1920)
        scroll.assert_called_once_with(guide.OPEN_GUIDE, 1080, 1920)
        tap.assert_called_once_with("open-node")
        def wait_dismissed(label, predicate, timeout=40):
            self.assertIsNone(predicate(root("Add event", guide.CONSENT)))
            self.assertIsNone(predicate(root("Add event", guide.RESULT)))
            self.assertTrue(predicate(root("Add event")))
        with patch.object(guide.ui, "key") as key, patch.object(guide.ui, "wait", side_effect=wait_dismissed), patch.object(guide.ui, "tap") as tap:
            guide.dismiss_without_search()
        key.assert_called_once_with("KEYCODE_BACK")
        tap.assert_not_called()

    def test_pending_card_reopened_offline_before_network_restore(self):
        pending = root(guide.INTRO, guide.CONSENT)
        result = root(guide.RESULT, guide.CITY)
        for after in (pending, result):
            events = []
            with patch.object(guide, "open_pending_guide", side_effect=lambda *args: events.append("reopen")), patch.object(guide, "assert_disconnected", side_effect=lambda *args: events.append("offline")), patch.object(guide.ui, "snapshot", side_effect=lambda: (events.append("snapshot"), pending if events.count("snapshot") == 1 else after)[1]), patch.object(guide.ui, "shell", side_effect=lambda *args: events.append(args)), patch.object(guide, "wait_online_network_ready", side_effect=lambda: events.append("online-ready")), patch.object(guide, "offline_state", side_effect=lambda: (events.append("online"), ("OFF", "PRESENT"))[1]), patch.object(guide.ui, "tap") as tap:
                if after is result:
                    with self.assertRaises(ValueError):
                        guide.reopen_pending_online(1080, 1920)
                else:
                    guide.reopen_pending_online(1080, 1920)
            self.assertEqual(events, ["reopen", "offline", "snapshot", ("cmd", "connectivity", "airplane-mode", "disable"), ("svc", "wifi", "enable"), ("svc", "data", "enable"), "online-ready", "online", "snapshot"])
            tap.assert_not_called()

    def test_create_entry_state_requires_positive_enabled_clickable_own_app_action(self):
        def node(root, text, *, pkg=guide.ui.PACKAGE, enabled="true", clickable="true", bounds="[10,20][100,60]"):
            return ET.SubElement(root, "node", {"package": pkg, "text": text, "enabled": enabled,
                "clickable": clickable, "bounds": bounds})
        for expected, enabled, clickable, bounds in (("HOME", "true", "true", "[10,20][100,60]"),
                ("APP_OTHER", "false", "true", "[10,20][100,60]"),
                ("APP_OTHER", "true", "false", "[10,20][100,60]"),
                ("APP_OTHER", "true", "true", "[0,0][0,0]"),
                ("APP_OTHER", "true", "true", "[10,1910][100,2000]")):
            frame = root(guide.ui.SETTINGS)
            action = node(frame, guide.CREATE_TRIP, enabled=enabled, clickable=clickable, bounds=bounds)
            actual = guide.create_entry_state(frame, 1080, 1920)
            self.assertEqual(actual, (expected, action if expected == "HOME" else None))
        frame = root(guide.ui.SETTINGS)
        parent = node(frame, "")
        node(parent, guide.CREATE_TRIP, clickable="false")
        self.assertEqual(guide.create_entry_state(frame, 1080, 1920), ("HOME", parent))
        node(frame, guide.CREATE_TRIP)
        self.assertEqual(guide.create_entry_state(frame, 1080, 1920), ("APP_OTHER", None))
        frame = root(guide.ui.SETTINGS)
        node(frame, guide.CREATE_TRIP, pkg="android")
        self.assertEqual(guide.create_entry_state(frame, 1080, 1920), ("APP_OTHER", None))
        frame = root(guide.ui.SETTINGS)
        node(frame, guide.CREATE_TRIP)
        node(frame, guide.TRIP_EDITOR, clickable="false")
        self.assertEqual(guide.create_entry_state(frame, 1080, 1920), ("EDITOR", None))
        for pkg in guide.SYSTEM_WINDOWS:
            overlay = node(frame, "system", pkg=pkg, enabled="false", bounds="[0,0][1080,1920]")
            self.assertEqual(guide.create_entry_state(frame, 1080, 1920), ("APP_OTHER", None))
            frame.remove(overlay)

    def test_create_recovery_once_and_no_blind_retap(self):
        def node(frame, text, pkg=guide.ui.PACKAGE):
            return ET.SubElement(frame, "node", {"package": pkg, "text": text, "enabled": "true",
                "clickable": "true", "bounds": "[10,20][100,60]"})
        home = root(guide.ui.SETTINGS)
        action = node(home, guide.CREATE_TRIP)
        editor = root()
        node(editor, guide.TRIP_EDITOR)
        anr = root(guide.ui.SETTINGS)
        node(anr, guide.CREATE_TRIP)  # Stale own-app Home beneath launcher overlay.
        node(anr, guide.LAUNCHER_ANR, "android")
        wait_button = node(anr, "Wait", "android")
        self.assertEqual(guide.create_entry_state(anr, 1080, 1920), ("ANR", wait_button))
        def exercise(frames, error=None):
            remaining = iter(frames)
            def wait(_label, predicate, timeout=40):
                for frame in remaining:
                    result = predicate(frame)
                    if result is not None:
                        return result
                raise AssertionError("synthetic wait timeout")
            with patch.object(guide.ui, "wait", side_effect=wait), patch.object(guide.ui, "tap") as tap, patch.object(guide.ui, "launch") as launch:
                if error is None:
                    guide.open_fixture_editor(1080, 1920)
                else:
                    with self.assertRaisesRegex((AssertionError, ValueError), error):
                        guide.open_fixture_editor(1080, 1920)
                return [c.args[0] for c in tap.call_args_list], launch.call_count
        self.assertEqual(exercise([home, home, editor]), ([action], 0))
        self.assertEqual(exercise([anr, home, editor]), ([wait_button, action], 1))
        self.assertEqual(exercise([anr, anr], "Repeated launcher ANR"), ([wait_button], 1))
        self.assertEqual(exercise([home, anr], "no retap"), ([action], 0))
        self.assertEqual(exercise([home, home], "synthetic wait timeout"), ([action], 0))
        self.assertEqual(exercise([editor], "already open"), ([], 0))

    def test_immutable_release_source_and_asset_preflight_fail_closed(self):
        variant = guide.normal(guide.BUILD)
        self.assertEqual(variant[2], "main-preview-1221")
        self.assertEqual(guide.BUILD + 3, 1224)
        feed = [{"tag_name": variant[2], "draft": False, "prerelease": True, "target_commitish": guide.SOURCE}]
        with tempfile.TemporaryDirectory() as temp:
            assets = Path(temp) / "assets"
            entry_value = (guide.BUILD, "0.3.0", {"size": 12345}, {})
            with patch.object(guide, "read", return_value=json.dumps(feed).encode()), patch.object(guide, "exact_entry", return_value=entry_value) as entry, patch.object(guide, "validate_asset") as validate, patch.object(guide, "packaging", return_value=12345) as packaging:
                guide.preflight(assets)
            entry.assert_called_once_with(feed, variant)
            validate.assert_called_once_with(entry_value, guide.APK_SHA, guide.SIGNER, assets)
            self.assertEqual((assets / guide.SIZE_RECEIPT).read_bytes(), b"12345\n")
            for invalid_size in (0, True, -1, guide.MAX_APK_BYTES + 1):
                with patch.object(guide, "read", return_value=json.dumps(feed).encode()), patch.object(guide, "exact_entry", return_value=(guide.BUILD, "0.3.0", {"size": invalid_size}, {})), patch.object(guide, "validate_asset") as rejected:
                    with self.assertRaises(ValueError):
                        guide.preflight(Path(temp) / "invalid-size")
                rejected.assert_not_called()
            mismatch = Path(temp) / "wrong-length"
            with patch.object(guide, "read", return_value=json.dumps(feed).encode()), patch.object(guide, "exact_entry", return_value=entry_value), patch.object(guide, "validate_asset"), patch.object(guide, "packaging", return_value=12344):
                with self.assertRaises(ValueError):
                    guide.preflight(mismatch)
            self.assertFalse((mismatch / guide.SIZE_RECEIPT).exists())
            packaging.assert_called_once_with(assets / variant[3], "normal")
            bad = [dict(feed[0], target_commitish="main")]
            with patch.object(guide, "read", return_value=json.dumps(bad).encode()), patch.object(guide, "validate_asset") as validate:
                with self.assertRaises(ValueError):
                    guide.preflight(Path(temp) / "wrong-source")
            validate.assert_not_called()
            self.assertFalse((Path(temp) / "wrong-source").exists())

    def test_ui_rechecks_exact_canonical_size_receipt_and_digest(self):
        with tempfile.TemporaryDirectory() as temp:
            assets = Path(temp)
            apk = assets / guide.normal(guide.BUILD)[3]
            apk.write_bytes(b"fake!")
            receipt = assets / guide.SIZE_RECEIPT
            with self.assertRaises(FileNotFoundError):
                guide.verified_apk(assets)
            for value in (b"0\n", b"05\n", b"5", b"5\nextra", b"6\n", b"999999999\n"):
                receipt.write_bytes(value)
                with patch.object(guide.ui, "digest", return_value=guide.APK_SHA):
                    with self.assertRaises(ValueError):
                        guide.verified_apk(assets)
            receipt.write_bytes(b"5\n")
            with patch.object(guide.ui, "digest", return_value="wrong"):
                with self.assertRaises(ValueError):
                    guide.verified_apk(assets)
            with patch.object(guide.ui, "digest", return_value=guide.APK_SHA):
                self.assertEqual(guide.verified_apk(assets), apk)


if __name__ == "__main__":
    unittest.main()
