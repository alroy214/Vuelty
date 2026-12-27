import copy
from contextlib import ExitStack
from pathlib import Path
import unittest
from types import SimpleNamespace
from unittest.mock import patch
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

    def ota_pair(self):
        b, t, bs, ts, source = acceptance.OTA_ONLY_PAIR
        return SimpleNamespace(mode="ota_only", baseline_build=b, target_build=t,
            baseline_sha256=bs, target_sha256=ts, target_source=source)

    def test_ota_only_is_explicit_and_pinned(self):
        self.assertFalse(acceptance.ota_only(self.pair()))
        args = self.ota_pair()
        acceptance.require_pair(args)
        self.assertEqual(acceptance.OTA_ONLY_BASE_SOURCE,
                         "83ec5d3019e303121625fd19cb2ad40298f01292")
        self.assertEqual(acceptance.OTA_ONLY_PAIR, (1223, 1224,
            "b8defc8dc8c0e34c31154b3c5fa03de23fe290719de50492022eb7bf8ca3c0da",
            "4bd3b03256b78e941ecb03291462fd53a7978a3a353af4594337aa39f5cfdda8",
            "2fe3468d37a1caa9ccca33a4d451f78a15e4558a"))
        old = SimpleNamespace(mode="ota_only", baseline_build=1221, target_build=1222,
            baseline_sha256="c49aa7d262044dbc9fac4c9e5bef881afa6b265464ca832043603162f0c90887",
            target_sha256="f50eafe034470b1054b54ad725d36de53bebb6675b92486f176174f9103b7536",
            target_source="5aedfa15651b68ef4335d32f3ad3ae1f56d6b73b")
        with self.assertRaises(ValueError):
            acceptance.require_pair(old)
        for field, value in (("mode", "skip"), ("baseline_build", 1222),
                             ("target_build", 1225), ("baseline_sha256", "1" * 64),
                             ("target_sha256", "2" * 64), ("target_source", "3" * 40)):
            bad = self.ota_pair()
            setattr(bad, field, value)
            with self.assertRaises(ValueError):
                acceptance.require_pair(bad)

    def test_only_explicit_ota_uses_reviewed_fixture_guard(self):
        from vuelty_signed_online_guide_acceptance import open_fixture_editor
        with patch.object(acceptance.ui, "make_fixture", return_value="date") as fixture, \
                patch.object(acceptance, "wait_standalone_baseline_home") as wait:
            self.assertEqual(acceptance.make_retention_fixture(self.ota_pair(), 900, 1200), "date")
            fixture.assert_called_once_with(900, 1200, open_editor=open_fixture_editor)
            wait.assert_not_called()
            fixture.reset_mock()
            self.assertEqual(acceptance.make_retention_fixture(self.pair(), 900, 1200), "date")
            fixture.assert_called_once_with(900, 1200)
            wait.assert_called_once_with()

    def test_ota_only_skips_components_only_after_verified_native_retention(self):
        for mode in ("full", "ota_only"):
            args = self.ota_pair()
            args.mode = mode
            args.assets = Path("/synthetic")
            args.profile = "tablet"
            ui = acceptance.ui
            with self.subTest(mode=mode), ExitStack() as stack:
                def mock(obj, name, **kw):
                    return stack.enter_context(patch.object(obj, name, **kw))
                mock(ui, "shell", side_effect=lambda *items: "1" if items[0] == "getprop" else "")
                mock(ui, "digest", side_effect=(args.baseline_sha256, args.target_sha256))
                mock(ui, "display_profile", return_value=(900, 1200, 160))
                mock(ui, "assert_effective_display")
                mock(acceptance, "wait_online_network_ready")
                adb = mock(ui, "adb", return_value="Success")
                mock(ui, "installed_identity", side_effect=[(args.baseline_build + 3, 42)] + [(args.target_build + 3, 42)] * 4)
                mock(ui, "first_install_time", return_value="unchanged")
                installed_bytes = mock(ui, "assert_installed_bytes")
                mock(ui, "launch")
                mock(acceptance, "make_retention_fixture", return_value="retained-date")
                fixture = mock(ui, "verify_fixture")
                updater = mock(ui, "updater")
                mock(ui, "open_install_success")
                mock(ui, "reset_activity")
                no_engine = mock(acceptance, "no_engine")
                choose_engine = mock(acceptance, "choose_engine")
                offline_ask = mock(acceptance, "offline_ask")
                verify_engine = mock(acceptance, "verify_engine_bytes")
                acceptance.exercise(args)
                adb.assert_called_once_with("install", str(args.assets / acceptance.normal(args.baseline_build)[3]))
                updater.assert_called_once()
                self.assertEqual(installed_bytes.call_args_list[0].args, (args.baseline_sha256,))
                self.assertEqual(installed_bytes.call_args_list[1].args, (args.target_sha256,))
                self.assertEqual(fixture.call_count, 2 if mode == "ota_only" else 3)
                self.assertEqual(no_engine.call_count, 2)
                for action in (choose_engine, offline_ask, verify_engine):
                    self.assertEqual(action.call_count, 0 if mode == "ota_only" else 1)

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

    def test_preview_offer_observer_uses_only_exact_app_labels_and_finite_network_state(self):
        def root(label, package="com.vuelty.travel.preview"):
            node = ET.Element("node", {"package":package, "text":label})
            result = ET.Element("hierarchy")
            result.append(node)
            return result
        allowed = (("Checking for an update…", "CHECKING"),
                   ("No newer Preview is available.", "NO_OFFER"),
                   ("Could not check for updates. Try again.", "UNAVAILABLE"),
                   ("This installation does not use the Preview update channel.", "UNSUPPORTED"))
        for label, state in allowed:
            self.assertEqual(acceptance.preview_offer_state(root(label),False),state)
            self.assertEqual(acceptance.preview_offer_state(root(label,"android"),False),"UNOBSERVED")
        private = root("unreviewed /private/value")
        self.assertEqual(acceptance.preview_offer_state(private,False),"UNOBSERVED")
        self.assertEqual(acceptance.preview_offer_state(root("Preview 0.3.0 is available."),True),"AVAILABLE")
        with patch.object(acceptance,"offline_state",return_value=("unreviewed","unreviewed")), patch("builtins.print") as output:
            observe=acceptance.new_preview_offer_observer()
            observe(private,False); observe(private,False)
            observe(root(allowed[1][0]),False)
        self.assertEqual([call.args[0] for call in output.call_args_list],
                         ["Preview offer stage: UNOBSERVED; airplane=UNKNOWN default=UNKNOWN",
                          "Preview offer stage: NO_OFFER; airplane=UNKNOWN default=UNKNOWN"])

    def test_qwen_observer_never_treats_partial_or_invalid_as_ready(self):
        def root(*labels, package=acceptance.ui.PACKAGE):
            result = ET.Element("hierarchy")
            for label in labels:
                ET.SubElement(result, "node", {"package":package, "text":label})
            return result
        saved = "Model file stored on this device. The engine is separate."
        remove = "Remove Qwen file"
        self.assertEqual(acceptance.qwen_download_state(root(saved, remove)), "READY")
        self.assertEqual(acceptance.qwen_download_state(root(saved)), "PARTIAL_READY_LABELS")
        self.assertEqual(acceptance.qwen_download_state(root(remove)), "PARTIAL_READY_LABELS")
        self.assertEqual(acceptance.qwen_download_state(root(saved, remove, "The model file cannot be used.")), "INVALID")
        self.assertEqual(acceptance.qwen_download_state(root("Qwen could not be saved or removed. Check free space and the connection, then try again.")), "ERROR")
        for progress, state in ((0,"DOWNLOADING_0"), (1,"DOWNLOADING_1_24"), (25,"DOWNLOADING_25_49"),
                                (50,"DOWNLOADING_50_74"), (75,"DOWNLOADING_75_98"), (99,"DOWNLOADING_99")):
            self.assertEqual(acceptance.qwen_download_state(root(f"Downloading Qwen: {progress}%")),state)
        self.assertEqual(acceptance.qwen_download_state(root(saved, remove, package="android")), "MANAGER_NOT_VISIBLE")
        self.assertEqual(acceptance.qwen_download_state(root("private /unreviewed/path", "AI & offline")), "UNCLASSIFIED")
        self.assertEqual(acceptance.qwen_download_state(root("Downloading Qwen: 100%", "AI & offline")), "UNCLASSIFIED")
        with patch.object(acceptance, "offline_state", return_value=("unreviewed", "unreviewed")), patch("builtins.print") as output:
            acceptance.report_qwen_state("ERROR")
        self.assertEqual(output.call_args.args[0], "Qwen download stage: ERROR; airplane=UNKNOWN default=UNKNOWN")

    def test_qwen_wait_only_returns_for_both_exact_ready_labels_and_fails_terminal_error(self):
        def root(*labels):
            result = ET.Element("hierarchy")
            for label in labels:
                ET.SubElement(result, "node", {"package":acceptance.ui.PACKAGE, "text":label})
            return result
        def complete(label, predicate, timeout):
            self.assertEqual(timeout, 1830)
            self.assertIsNone(predicate(root("Downloading Qwen: 98%")))
            self.assertIsNone(predicate(root("Remove Qwen file")))
            return predicate(root("Remove Qwen file", "Model file stored on this device. The engine is separate."))
        with patch.object(acceptance.ui, "wait", side_effect=complete), patch.object(acceptance, "report_qwen_state") as report:
            acceptance.wait_qwen_ready()
        self.assertEqual([call.args[0] for call in report.call_args_list],
                         ["TAP_SENT", "DOWNLOADING_75_98", "PARTIAL_READY_LABELS", "READY"])
        def failed(label, predicate, timeout):
            return predicate(root("The model file cannot be used."))
        with patch.object(acceptance.ui, "wait", side_effect=failed), patch.object(acceptance, "report_qwen_state"), patch.object(acceptance, "report_transfer_proof") as proof:
            with self.assertRaisesRegex(AssertionError, "INVALID"):
                acceptance.wait_qwen_ready()
            proof.assert_called_once_with("QWEN")

    def test_component_copy_schemas_keep_exact_state_labels_separate(self):
        def root(*labels, package=acceptance.ui.PACKAGE):
            result = ET.Element("hierarchy")
            for label in labels:
                ET.SubElement(result, "node", {"package": package, "text": label})
            return result
        for kind, schema in acceptance.COMPONENT_COPY.items():
            with self.subTest(kind=kind):
                self.assertEqual(acceptance.engine_download_state(root(schema["ready"]), schema), "READY")
                self.assertEqual(acceptance.engine_download_state(root(schema["error"], schema["ready"]), schema), "ERROR")
                self.assertEqual(acceptance.engine_download_state(root(schema["available"]), schema), "AVAILABLE")
                self.assertEqual(acceptance.qwen_download_state(root(schema["model_saved"], "Remove Qwen file"), schema), "READY")
                self.assertEqual(acceptance.qwen_download_state(root(schema["model_saved"]), schema), "PARTIAL_READY_LABELS")
                self.assertEqual(acceptance.qwen_download_state(root(schema["model_invalid"], schema["model_saved"], "Remove Qwen file"), schema), "INVALID")
                self.assertEqual(acceptance.engine_download_state(root(schema["ready"], package="android"), schema), "MANAGER_NOT_VISIBLE")
                self.assertEqual(acceptance.qwen_download_state(root(schema["model_saved"], "Remove Qwen file", package="android"), schema), "MANAGER_NOT_VISIBLE")
                other = acceptance.COMPONENT_COPY["legacy" if kind == "offline_ai" else "offline_ai"]
                self.assertEqual(acceptance.engine_download_state(root(schema["manager"], other["ready"]), schema), "UNCLASSIFIED")
                self.assertEqual(acceptance.qwen_download_state(root(schema["manager"], other["model_saved"], "Remove Qwen file"), schema), "PARTIAL_READY_LABELS")

    def test_component_manager_requires_one_reviewed_title_and_exact_heading(self):
        ui = acceptance.ui
        def root(*labels):
            result = ET.Element("hierarchy")
            for label in labels:
                ET.SubElement(result, "node", {"package": ui.PACKAGE, "text": label})
            return result
        for kind, schema in acceptance.COMPONENT_COPY.items():
            with self.subTest(kind=kind), patch.object(ui, "home_settings"), patch.object(ui, "search_scroll", return_value="control") as seek, patch.object(ui, "tap") as tap, patch.object(ui, "wait", side_effect=lambda _label, predicate: predicate(root(schema["manager"]))):
                self.assertEqual(acceptance.component_manager(900, 1200), schema)
                self.assertEqual([call.args for call in seek.call_args_list], [("On-device model", 900, 1200), (schema["heading"], 900, 1200)])
                tap.assert_called_once_with("control")
        for ambiguous in (root("Unreviewed"), root("AI", "AI & offline"), root("AI", "AI")):
            def fail(_label, predicate):
                self.assertIsNone(predicate(ambiguous))
                raise AssertionError("ambiguous manager")
            with patch.object(ui, "home_settings"), patch.object(ui, "search_scroll", return_value="control") as seek, patch.object(ui, "tap") as tap, patch.object(ui, "wait", side_effect=fail):
                with self.assertRaisesRegex(AssertionError, "ambiguous manager"):
                    acceptance.component_manager(900, 1200)
                seek.assert_called_once_with("On-device model", 900, 1200)
                tap.assert_called_once_with("control")

    def test_transfer_proof_is_exact_finite_and_scoped_to_current_app_process(self):
        raw = "\n".join(("phase=QWEN_ORIGIN_CONNECT reason=DNS",
            "phase=PREVIEW_HTTP reason=HTTP_RATE_LIMIT",
            "phase=QWEN_VERIFY reason=INVALID private=/unsafe",
            "phase=QWEN_UNKNOWN reason=IO",
            "phase=QWEN_BODY_READ reason=TIMEOUT"))
        self.assertEqual(acceptance.fixed_transfer_proof(raw, "QWEN"), ("QWEN_BODY_READ", "TIMEOUT"))
        self.assertEqual(acceptance.fixed_transfer_proof(raw, "PREVIEW"), ("PREVIEW_HTTP", "HTTP_RATE_LIMIT"))
        self.assertEqual(acceptance.fixed_transfer_proof("phase=PREVIEW_BODY reason=SECRET", "PREVIEW"), ("UNOBSERVED", "UNOBSERVED"))
        with patch.object(acceptance.ui, "shell", return_value="123"), patch.object(acceptance.ui, "adb", return_value=raw) as adb, patch("builtins.print") as output:
            acceptance.report_transfer_proof("QWEN")
        adb.assert_called_once_with("logcat", "--pid=123", "-d", "-t", "200", "-v", "raw", "-s", "VueltyTransferProof:I", "*:S")
        output.assert_called_once_with("QWEN transfer proof: phase=QWEN_BODY_READ reason=TIMEOUT", flush=True)
        with patch.object(acceptance.ui, "shell", return_value="123 321"), patch.object(acceptance.ui, "adb") as adb, patch("builtins.print") as output:
            acceptance.report_transfer_proof("PREVIEW")
        adb.assert_not_called()
        output.assert_called_once_with("PREVIEW transfer proof: phase=UNOBSERVED reason=UNOBSERVED", flush=True)

    def test_baseline_home_only_recovers_exact_android_launcher_anr(self):
        def root(*pairs):
            result = ET.Element("hierarchy")
            for package, label in pairs:
                ET.SubElement(result, "node", {"package":package, "text":label})
            return result
        app = acceptance.ui.PACKAGE
        home = root((app,"Create a trip"),(app,acceptance.ui.SETTINGS))
        anr = root(("android","Pixel Launcher isn't responding"))
        self.assertEqual(acceptance.baseline_home_state(home),"HOME")
        self.assertEqual(acceptance.baseline_home_state(anr),"KNOWN_LAUNCHER_ANR")
        self.assertEqual(acceptance.baseline_home_state(root((app,"Pixel Launcher isn't responding"))),"APP_OTHER")
        self.assertEqual(acceptance.baseline_home_state(root(("com.android.launcher3","Create a trip"))),"LAUNCHER")
        self.assertEqual(acceptance.baseline_home_state(root(("other","private label"))),"OTHER_WINDOW")
        states = iter((anr,home))
        def observed(label, predicate, timeout=40):
            return predicate(next(states))
        with patch.object(acceptance.ui,"wait",side_effect=observed), patch.object(acceptance.ui,"visible",return_value="exact-wait") as visible, patch.object(acceptance.ui,"tap") as tap, patch.object(acceptance.ui,"launch") as launch:
            acceptance.wait_standalone_baseline_home()
        visible.assert_called_once_with("Wait","android")
        tap.assert_called_once_with("exact-wait")
        launch.assert_called_once_with()

    def test_scroll_waits_for_positive_visible_bounds_before_returning_exact_control(self):
        ui = acceptance.ui
        def root(bounds, enabled="true", system=None, system_enabled="true"):
            result = ET.Element("hierarchy")
            app = ET.SubElement(result, "node", {"package": ui.PACKAGE, "enabled": "true", "bounds": "[0,0][1080,1920]"})
            ET.SubElement(app, "node", {"package": ui.PACKAGE, "text": "Download and verify", "enabled": enabled, "bounds": bounds})
            if system:
                ET.SubElement(result, "node", {"package": system, "enabled": system_enabled, "bounds": "[0,0][1080,1920]"})
            return result
        frames = (root("[0,0][0,0]"), root("[5,1900][50,2000]"), root("[10,20][100,55]", "false"), root("[10,600][100,680]"))
        with patch.object(ui, "snapshot", side_effect=frames), patch.object(ui, "shell") as shell:
            node = ui.search_scroll("Download and verify", 1080, 1920)
        self.assertEqual(ui.point(node), ("55", "640"))
        self.assertEqual(shell.call_count, 3)
        self.assertTrue(all(c.args[:2] == ("input", "swipe") for c in shell.call_args_list))
        with patch.object(ui, "snapshot", return_value=root("[0,0][0,0]")), patch.object(ui, "shell") as shell:
            with self.assertRaisesRegex(AssertionError, "Not visible after bounded scrolling"):
                ui.search_scroll("Download and verify", 1080, 1920)
        self.assertEqual(shell.call_count, 8)
        with patch.object(ui, "snapshot", return_value=root("[0,0][0,0]", system="com.android.settings")), patch.object(ui, "shell") as shell:
            with self.assertRaisesRegex(AssertionError, "Refusing app action in system"):
                ui.search_scroll("Download and verify", 1080, 1920)
        shell.assert_not_called()
        for system in ("android", "com.android.settings", "com.google.android.packageinstaller",
                       "com.android.packageinstaller", "com.android.permissioncontroller", "com.google.android.permissioncontroller"):
            for overlay_enabled in ("true", "false"):
                # Valid app coordinates do not authorize a tap through an overlay.
                with self.subTest(system=system, overlay_enabled=overlay_enabled), patch.object(ui, "snapshot", return_value=root("[10,600][100,680]", system=system, system_enabled=overlay_enabled)), patch.object(ui, "shell") as shell:
                    with self.assertRaisesRegex(AssertionError, "Refusing app action in system"):
                        ui.search_scroll("Download and verify", 1080, 1920)
                    shell.assert_not_called()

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
