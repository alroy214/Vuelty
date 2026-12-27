#!/usr/bin/env python3
"""Actual normal Preview OTA, separate signed engine and offline Qwen UI acceptance.
Disposable emulator only; no direct target/engine installs or model injection.
"""
import argparse
import json
import re
import tempfile
import time
from pathlib import Path

import vuelty_signed_server_upgrade_ui as ui
from vuelty_signed_ai_acceptance import (PROMPT, SIGNER, assert_disconnected, exact_entry,
    offline_state, open_ask, packaging, wait_disconnected, wait_online_network_ready)
from vuelty_preview_server_upgrade_preflight import DIGEST, FEED, ORIGIN, read, require, validate_asset

ENGINE_PACKAGE = "com.vuelty.travel.engine.preview"
ENGINE_LABEL = "Vuelty Engine (Preview)"
ENGINE_TAG = "engine-preview-2"
ENGINE_NAME = "vuelty-engine-preview-2.apk"
ENGINE_SHA = "6d9ff37458567fe6af7ea4aeb173e6edaef821f66ab69591833250b39079e6b3"
ENGINE_SOURCE = "12a98fabe77959b1f395200a2e9cfcad57cf789c"
ENGINE_MANIFEST_SHA = "6c96fc979adbb9fb01949ee921f337ea9bd37fa45766a07b1fd77a5c2ab1a428"
ENGINE_BYTES = 49199222
CHOICE = "Use offline AI"
INSTALLERS = ("com.google.android.packageinstaller", "com.android.packageinstaller")
OTA_ONLY_BASE_SOURCE = "83ec5d3019e303121625fd19cb2ad40298f01292"
OTA_ONLY_PAIR = (1223, 1224,
    "b8defc8dc8c0e34c31154b3c5fa03de23fe290719de50492022eb7bf8ca3c0da",
    "4bd3b03256b78e941ecb03291462fd53a7978a3a353af4594337aa39f5cfdda8",
    "2fe3468d37a1caa9ccca33a4d451f78a15e4558a")


def ota_only(args):
    mode = getattr(args, "mode", "full")
    require(mode in ("full", "ota_only"), "Unknown acceptance mode")
    return mode == "ota_only"


def normal(build):
    return (build, "normal", f"main-preview-{build}", f"Vuelty-Preview-v0.3.0-build-{build}.apk")


def require_pair(args):
    require(0 < args.baseline_build < args.target_build < 1000000000, "Increasing approved builds required")
    require(all(DIGEST.fullmatch(p) for p in (args.baseline_sha256, args.target_sha256)), "Exact APK SHA256 required")
    require(len({args.baseline_sha256, args.target_sha256, ENGINE_SHA}) == 3, "Distinct APK identities required")
    require(re.fullmatch(r"[0-9a-f]{40}", args.target_source), "Exact reviewed target source required")
    if ota_only(args):
        require((args.baseline_build, args.target_build, args.baseline_sha256,
                 args.target_sha256, args.target_source) == OTA_ONLY_PAIR,
                "OTA-only mode requires exact reviewed Normal1223 to Normal1224 pair")


def exact_public_release(feed, tag):
    matches = [r for r in feed if isinstance(r, dict) and r.get("tag_name") == tag]
    require(len(matches) == 1, "Missing or ambiguous exact release")
    r = matches[0]
    require(r.get("draft") is False and r.get("prerelease") is True, "Public Preview required")
    return r


def check_engine_release(feed):
    r = exact_public_release(feed, ENGINE_TAG)
    require(r.get("target_commitish") == ENGINE_SOURCE, "Wrong engine source")
    assets = r.get("assets")
    require(isinstance(assets, list) and all(isinstance(a, dict) for a in assets), "Invalid engine inventory")
    for name, sha, size in ((ENGINE_NAME, ENGINE_SHA, ENGINE_BYTES), ("engine-release-manifest.json", ENGINE_MANIFEST_SHA, None)):
        found = [a for a in assets if a.get("name") == name]
        require(len(found) == 1, "Missing or ambiguous engine asset")
        a = found[0]
        require(a.get("digest") == "sha256:" + sha and a.get("browser_download_url") == ORIGIN + ENGINE_TAG + "/" + name, "Engine receipt mismatch")
        require(type(a.get("size")) is int and (a["size"] == size if size is not None else 0 < a["size"] <= 32768), "Wrong engine asset size")


def preflight(args):
    feed = json.loads(read(FEED, 2 * 1024 * 1024))
    require(isinstance(feed, list) and len(feed) <= 20, "Invalid public feed")
    # Exact normal target must be newest eligible canonical offer. No older or unrelated tag substitution.
    for r in feed:
        if isinstance(r, dict) and r.get("draft") is False and r.get("prerelease") is True:
            m = re.fullmatch(r"main-preview-([1-9][0-9]{0,8})", str(r.get("tag_name", "")))
            if m:
                require(int(m[1]) <= args.target_build, "Newer normal offer exists")
    require(exact_public_release(feed, normal(args.target_build)[2]).get("target_commitish") == args.target_source, "Target release source mismatch")
    if ota_only(args):
        require(exact_public_release(feed, normal(args.baseline_build)[2]).get("target_commitish")
                == OTA_ONLY_BASE_SOURCE, "Baseline release source mismatch")
    else:
        check_engine_release(feed)
    args.assets.mkdir(parents=True, exist_ok=False)
    for build, sha in ((args.baseline_build, args.baseline_sha256), (args.target_build, args.target_sha256)):
        variant = normal(build)
        validate_asset(exact_entry(feed, variant), sha, SIGNER, args.assets)
        size = packaging(args.assets / variant[3], "normal")
        print(f"Signed model/engine-free normal {build}: {size} bytes", flush=True)
    if ota_only(args):
        print("Exact public Normal1223/1224 sources and official normal APKs verified; no installation yet.", flush=True)
    else:
        print("Exact public source, official normal APKs and engine-2 immutable receipt verified; no installation yet.", flush=True)


def no_engine():
    require(not ui.shell("pm", "list", "packages", ENGINE_PACKAGE).strip(), "Unexpected installed engine")


def engine_installed():
    status = ui.shell("dumpsys", "package", ENGINE_PACKAGE)
    version = re.search(r"\bversionCode=(\d+)", status)
    return version is not None and version[1] == "2"


def verify_engine_bytes():
    path = ui.shell("pm", "path", ENGINE_PACKAGE).strip()
    require(re.fullmatch(r"package:/data/app/[^\n]+/base\.apk", path), "Unexpected or split installed engine")
    with tempfile.TemporaryDirectory(prefix="vuelty-installed-engine-") as temp:
        apk = Path(temp) / ENGINE_NAME
        ui.adb("pull", path.removeprefix("package:"), str(apk))
        require(apk.stat().st_size == ENGINE_BYTES and ui.digest(apk) == ENGINE_SHA, "Installed engine differs from the official V3 receipt")


COMPONENT_COPY = {
    "legacy": {
        "manager": "AI & offline", "heading": "On-device engine",
        "error": "Could not complete the engine action. Try again.",
        "invalid": "The saved engine file is invalid.",
        "blocked": "The engine cannot be installed on this device.",
        "unreleased": "A separate signed engine is not available yet. You can still download the model below.",
        "ready": "Engine verified. Ready to install.", "checking": "Checking engine…",
        "available": "Engine available.", "progress": r"Downloading engine… [0-9]{1,2}%",
        "download": r"Download engine \(.*\)", "install": "Install engine", "installed": "Verified engine installed.",
        "model_invalid": "The model file cannot be used.", "model_checking": "Checking model…",
        "model_saved": "Model file stored on this device. The engine is separate.",
    },
    "offline_ai": {
        "manager": "AI", "heading": "Questions without internet",
        "error": "Action failed. Try again.",
        "invalid": "The downloaded file is invalid.",
        "blocked": "Offline AI support cannot be installed on this device.",
        "unreleased": "Support for offline questions is not available yet. You can still download Qwen.",
        "ready": "Download ready to install.", "checking": "Checking availability…",
        "available": "Offline AI support is available to download.", "progress": r"Downloading AI support… [0-9]{1,2}%",
        "download": r"Download AI support \(.*\)", "install": "Install AI support", "installed": "Offline AI support is installed.",
        "model_invalid": "The downloaded Qwen file cannot be used.", "model_checking": "Checking Qwen…",
        "model_saved": "Qwen is saved on this device. Offline AI support is also required.",
    },
}


def component_manager(width, height):
    ui.home_settings()
    ui.tap(ui.search_scroll("On-device model", width, height))
    def observed(root):
        matches = [kind for kind, labels in COMPONENT_COPY.items()
                   if ui.find(root, labels["manager"]) is not None]
        return matches[0] if len(matches) == 1 else None
    kind = ui.wait("one exact reviewed AI manager heading", observed)
    labels = COMPONENT_COPY[kind]
    ui.search_scroll(labels["heading"], width, height)
    print(f"Component copy schema: {kind}", flush=True)
    return labels


def engine_download_state(root, labels=COMPONENT_COPY["legacy"]):
    # Match only exact English labels from the reviewed signed engine card;
    # never emit raw UI text, IDs, URLs, logcat, or network dumps.
    for state, label in (
        ("ERROR", labels["error"]),
        ("INVALID_STAGED", labels["invalid"]),
        ("BLOCKED", labels["blocked"]),
        ("NOT_RELEASED", labels["unreleased"]),
    ):
        if ui.find(root, label) is not None:
            return state
    if ui.find(root, labels["ready"]) is not None:
        return "READY"
    if any(n.get("package") == ui.PACKAGE and re.fullmatch(labels["progress"], n.get("text", ""))
           for n in root.iter("node")):
        return "DOWNLOADING"
    if ui.find(root, labels["checking"]) is not None:
        return "CHECKING"
    if ui.find(root, labels["available"]) is not None:
        return "AVAILABLE"
    if ui.find(root, labels["manager"]) is None:
        return "MANAGER_NOT_VISIBLE"
    return "UNCLASSIFIED"


def report_engine_state(state):
    try:
        airplane, default = offline_state()
    except Exception:
        airplane, default = "UNKNOWN", "UNKNOWN"
    print(f"Engine download stage: {state}; airplane={airplane} default={default}", flush=True)


def wait_engine_ready(*, unpublished_diagnostic=False, labels=COMPONENT_COPY["legacy"]):
    # Only the nonpublic diagnostic lane observes the product's full 600-second deadline.
    timeout = 630 if unpublished_diagnostic else 360
    last = "TAP_SENT"
    observed_progress = False
    report_engine_state(last)

    def observed(root):
        nonlocal last, observed_progress
        state = engine_download_state(root, labels)
        if state != last:
            last = state
            report_engine_state(state)
        if state == "DOWNLOADING":
            observed_progress = True
        if state in {"ERROR", "INVALID_STAGED", "BLOCKED", "NOT_RELEASED"}:
            raise AssertionError(f"Engine download terminal UI state: {state}")
        return True if state == "READY" else None

    try:
        ui.wait(labels["ready"], observed, timeout=timeout)
    except AssertionError:
        report_engine_state(last)
        print(f"Engine download failure: progress_observed={observed_progress}", flush=True)
        raise
    print(f"Engine download verified-ready UI: progress_observed={observed_progress}", flush=True)


def qwen_download_state(root, labels=COMPONENT_COPY["legacy"]):
    # Exact labels from the signed normal component manager. No raw UI or network details.
    if ui.find(root, "Qwen could not be saved or removed. Check free space and the connection, then try again.") is not None:
        return "ERROR"
    if ui.find(root, labels["model_invalid"]) is not None:
        return "INVALID"
    saved = ui.find(root, labels["model_saved"]) is not None
    remove = ui.find(root, "Remove Qwen file") is not None
    if saved and remove:
        return "READY"
    if saved or remove:
        return "PARTIAL_READY_LABELS"
    progress = []
    for node in root.iter("node"):
        if node.get("package") != ui.PACKAGE:
            continue
        match = re.fullmatch(r"Downloading Qwen: ([0-9]{1,2})%", node.get("text", ""))
        if match:
            progress.append(int(match[1]))
    if len(progress) == 1:
        percent = progress[0]
        if percent == 0:
            return "DOWNLOADING_0"
        if percent < 25:
            return "DOWNLOADING_1_24"
        if percent < 50:
            return "DOWNLOADING_25_49"
        if percent < 75:
            return "DOWNLOADING_50_74"
        if percent < 99:
            return "DOWNLOADING_75_98"
        return "DOWNLOADING_99"
    if ui.find(root, labels["model_checking"]) is not None:
        return "CHECKING"
    if ui.find(root, "Download Qwen") is not None:
        return "AVAILABLE"
    if ui.find(root, labels["manager"]) is None:
        return "MANAGER_NOT_VISIBLE"
    return "UNCLASSIFIED"


def report_qwen_state(state):
    try:
        airplane, default = offline_state()
    except Exception:
        airplane, default = "UNKNOWN", "UNKNOWN"
    airplane = airplane if airplane in {"ON", "OFF", "UNKNOWN"} else "UNKNOWN"
    default = default if default in {"PRESENT", "ABSENT", "UNKNOWN"} else "UNKNOWN"
    print(f"Qwen download stage: {state}; airplane={airplane} default={default}", flush=True)


TRANSFER_PHASES = {
    "QWEN_PRESENCE", "QWEN_STORAGE", "QWEN_ORIGIN_CONNECT", "QWEN_CDN_CONNECT",
    "QWEN_ORIGIN_HTTP", "QWEN_CDN_HTTP", "QWEN_REDIRECT", "QWEN_HEADERS",
    "QWEN_STAGE", "QWEN_BODY_READ", "QWEN_BODY_WRITE", "QWEN_VERIFY", "QWEN_PUBLISH", "QWEN_DEADLINE",
    "PREVIEW_IDENTITY", "PREVIEW_CONNECT", "PREVIEW_HTTP", "PREVIEW_MIME",
    "PREVIEW_BODY", "PREVIEW_JSON", "PREVIEW_DEADLINE",
}
TRANSFER_REASONS = {
    "DNS", "TIMEOUT", "TLS", "IO", "SECURITY", "INVALID", "STATE", "OTHER",
    "HTTP_AUTH", "HTTP_RATE_LIMIT", "HTTP_NOT_FOUND", "HTTP_SERVER", "HTTP_OTHER",
}


def fixed_transfer_proof(raw, scope):
    # Only exact app-authored finite labels; raw log messages never reach CI output.
    pairs = []
    for line in raw.splitlines():
        match = re.fullmatch(r"phase=([A-Z_]+) reason=([A-Z_]+)", line)
        if match and match[1].startswith(scope + "_") and match[1] in TRANSFER_PHASES and match[2] in TRANSFER_REASONS:
            pairs.append((match[1], match[2]))
    return pairs[-1] if pairs else ("UNOBSERVED", "UNOBSERVED")


def report_transfer_proof(scope):
    # The real acceptance entrypoint already requires a disposable emulator and clean baseline.
    try:
        pid = ui.shell("pidof", ui.PACKAGE).strip()
        if not re.fullmatch(r"[1-9][0-9]{0,9}", pid):
            raise ValueError("Unexpected app process")
        raw = ui.adb("logcat", "--pid=" + pid, "-d", "-t", "200", "-v", "raw", "-s", "VueltyTransferProof:I", "*:S")
        phase, reason = fixed_transfer_proof(raw, scope)
    except Exception:
        phase, reason = "UNOBSERVED", "UNOBSERVED"
    print(f"{scope} transfer proof: phase={phase} reason={reason}", flush=True)


def wait_qwen_ready(labels=COMPONENT_COPY["legacy"]):
    # Match QwenModelDownload's existing 30-minute ceiling, within this 75-minute job.
    # An actual terminal error fails immediately; no second tap or reconnect.
    last = "TAP_SENT"
    report_qwen_state(last)

    def observed(root):
        nonlocal last
        state = qwen_download_state(root, labels)
        if state != last:
            last = state
            report_qwen_state(state)
        if state in {"ERROR", "INVALID"}:
            report_transfer_proof("QWEN")
            raise AssertionError(f"Qwen download terminal UI state: {state}")
        return True if state == "READY" else None

    try:
        ui.wait("exact saved model and Remove Qwen file", observed, timeout=1830)
    except AssertionError:
        report_qwen_state(last)
        raise


def baseline_home_state(root):
    if ui.find(root, "Create a trip") is not None and ui.find(root, ui.SETTINGS) is not None:
        return "HOME"
    if ui.find(root, "Pixel Launcher isn't responding", "android") is not None:
        return "KNOWN_LAUNCHER_ANR"
    packages = {node.get("package") for node in root.iter("node")}
    if ui.PACKAGE in packages:
        return "APP_OTHER"
    if packages & {"com.google.android.apps.nexuslauncher", "com.android.launcher3"}:
        return "LAUNCHER"
    if "android" in packages or "com.android.systemui" in packages:
        return "SYSTEM_OTHER"
    return "OTHER_WINDOW"


def wait_standalone_baseline_home():
    last = "UNOBSERVED"
    recovered = False

    def observed(root):
        nonlocal last
        state = baseline_home_state(root)
        if state != last:
            last = state
            print(f"Signed baseline home stage: {state}", flush=True)
        return state if state in {"HOME", "KNOWN_LAUNCHER_ANR"} else None

    where = ui.wait("signed baseline trip home or known Android launcher ANR", observed)
    if where == "KNOWN_LAUNCHER_ANR":
        # Same exact Android-only recovery already used by the updater harness.
        ui.tap(ui.visible("Wait", "android"))
        recovered = True
        ui.launch()
        where = ui.wait("signed baseline trip home after exact launcher recovery", observed)
    require(where == "HOME", "Repeated Android Pixel Launcher ANR" if recovered else "Signed baseline home unavailable")


def choose_engine(width, height):
    labels = component_manager(width, height)
    ui.search_scroll(labels["available"], width, height)
    no_engine()
    action = ui.wait("explicit engine download button", lambda root: ui.unique(n for n in root.iter("node") if n.get("package") == ui.PACKAGE and n.get("enabled") == "true" and re.fullmatch(labels["download"], n.get("text", ""))))
    ui.tap(action)
    wait_engine_ready(labels=labels)
    no_engine()  # Download must not install the separate package.
    ui.tap(ui.search_scroll(labels["install"], width, height))
    # Baseline updater already granted Vuelty unknown-source consent. If not, preserve explicit action.
    def next_action(root):
        permission = ui.find(root, "Allow installation")
        if permission is not None:
            return ("permission", permission)
        for package in INSTALLERS:
            if ui.find(root, ENGINE_LABEL, package) is not None:
                install = ui.find(root, "Install", package)
                if install is not None and install.get("enabled") == "true":
                    return ("install", install)
        return None
    stage, node = ui.wait("separate engine install prompt", next_action, timeout=120)
    if stage == "permission":
        ui.tap(node)
        ui.tap(ui.visible("Allow from this source", "com.android.settings"))
        ui.key("KEYCODE_BACK")
        ui.tap(ui.search_scroll(labels["install"], width, height))
        stage, node = ui.wait("engine installer after explicit permission", next_action, timeout=120)
    require(stage == "install", "No exact engine Android install confirmation")
    ui.tap(node)
    end = time.monotonic() + 120
    while time.monotonic() < end and not engine_installed():
        time.sleep(1)
    require(engine_installed(), "Engine code 2 not installed")
    verify_engine_bytes()
    print("Verified actual installed engine code 2 and exact official APK bytes", flush=True)
    def done(root):
        for package in INSTALLERS:
            if ui.find(root, ENGINE_LABEL, package) is not None and ui.find(root, "App installed.", package) is not None:
                return ui.find(root, "Done", package)
        return None
    ui.tap(ui.wait("exact separate engine successful install and Done", done))
    ui.reset_activity()
    require(component_manager(width, height) == labels, "Component UI schema changed after install")
    ui.search_scroll(labels["installed"], width, height)
    ui.search_scroll("Download Qwen", width, height)
    require(ui.find(ui.snapshot(), "Remove Qwen file") is None, "Unexpected pre-existing Qwen")
    ui.tap(ui.visible("Download Qwen"))
    wait_qwen_ready(labels=labels)
    ui.visible("Remove Qwen file")
    ui.visible(labels["model_saved"])
    ui.tap(ui.visible("Done"))
    ui.visible("Language and appearance")
    ui.tap(ui.visible("Done"))
    print("Verified exact separate installed engine bytes and explicit model download UI via Settings", flush=True)


def exact_checkbox(root):
    # Match the checkbox adjacent to the exact label in its row; never click another setting.
    label = ui.find(root, CHOICE)
    if label is None:
        return None
    parents = {child: parent for parent in root.iter() for child in parent}
    row = parents.get(label)
    if row is None:
        return None
    return ui.unique(n for n in row.iter("node") if n.get("package") == ui.PACKAGE and n.get("checkable") == "true")


def offline_ask(width, height):
    ui.shell("cmd", "connectivity", "airplane-mode", "enable")
    ui.shell("svc", "wifi", "disable")
    ui.shell("svc", "data", "disable")
    wait_disconnected()
    ui.reset_activity()
    open_ask()
    ui.search_scroll(CHOICE, width, height)
    checkbox = ui.wait("exact independent Qwen selection", exact_checkbox)
    require(checkbox.get("checked") == "false" and checkbox.get("enabled") == "true", "Independent inference must default unselected")
    ui.tap(checkbox)
    ui.wait("explicit independent Qwen selected", lambda root: True if (box := exact_checkbox(root)) is not None and box.get("checked") == "true" else None)
    entry = ui.wait("Ask entry", lambda root: ui.unique(n for n in root.iter("node") if n.get("package") == ui.PACKAGE and n.get("class") == "android.widget.EditText"))
    ui.tap(entry)
    ui.shell("input", "text", PROMPT.replace(" ", "%s"))
    ui.hide_keyboard()
    ui.visible(PROMPT)
    def answer(root):
        return ui.unique(n for n in root.iter("node") if n.get("package") == ui.PACKAGE and n.get("class") != "android.widget.EditText" and n.get("text", "").strip() == "VUELTY")
    require(answer(ui.snapshot()) is None, "Diagnostic output present before Send")
    send = ui.search_scroll("Send", width, height)
    assert_disconnected("before-independent-send")
    ui.tap(send)
    ui.wait("actual disconnected independent V3 main Ask response", answer, timeout=360)
    assert_disconnected("after-independent-answer")


def preview_offer_state(root, exact_available):
    # Read only the reviewed baseline's public updater labels. Do not emit a version,
    # a raw UI tree, failure body, or other unrelated screen content.
    if exact_available:
        return "AVAILABLE"
    matches = [state for state, label in (
        ("CHECKING", "Checking for an update…"),
        ("NO_OFFER", "No newer Preview is available."),
        ("UNAVAILABLE", "Could not check for updates. Try again."),
        ("UNSUPPORTED", "This installation does not use the Preview update channel."),
    ) if ui.find(root, label) is not None]
    return matches[0] if len(matches) == 1 else "UNOBSERVED"


def new_preview_offer_observer():
    seen = set()
    def observe(root, exact_available):
        state = preview_offer_state(root, exact_available)
        if state in seen:
            return
        seen.add(state)
        try:
            airplane, default = offline_state()
        except Exception:
            airplane, default = "UNKNOWN", "UNKNOWN"
        if airplane not in {"ON", "OFF", "UNKNOWN"}:
            airplane = "UNKNOWN"
        if default not in {"PRESENT", "ABSENT", "UNKNOWN"}:
            default = "UNKNOWN"
        print(f"Preview offer stage: {state}; airplane={airplane} default={default}", flush=True)
        if state == "UNAVAILABLE":
            report_transfer_proof("PREVIEW")
    return observe


def make_retention_fixture(args, width, height):
    if ota_only(args):
        # Deferred import: the guide harness itself imports our shared release helpers.
        from vuelty_signed_online_guide_acceptance import open_fixture_editor
        return ui.make_fixture(width, height, open_editor=open_fixture_editor)
    wait_standalone_baseline_home()
    return ui.make_fixture(width, height)


def exercise(args):
    require(ui.shell("getprop", "ro.kernel.qemu").strip() == "1", "Disposable emulator required")
    require(not ui.shell("pm", "list", "packages", ui.PACKAGE).strip(), "Clean baseline required")
    no_engine()
    base = args.assets / normal(args.baseline_build)[3]
    target = args.assets / normal(args.target_build)[3]
    require(ui.digest(base) == args.baseline_sha256 and ui.digest(target) == args.target_sha256, "Preflight input mismatch")
    width, height, density = ui.display_profile(args.profile)
    ui.shell("wm", "size", f"{width}x{height}")
    ui.shell("wm", "density", str(density))
    ui.assert_effective_display("size", f"{width}x{height}")
    ui.assert_effective_display("density", str(density))
    wait_online_network_ready()
    require("Success" in ui.adb("install", str(base)), "Only the verified baseline may be directly installed")
    version, uid = ui.installed_identity()
    require(version == args.baseline_build + 3, "Wrong baseline version")
    original_install = ui.first_install_time()
    ui.assert_installed_bytes(args.baseline_sha256)
    ui.launch()
    date = make_retention_fixture(args, width, height)
    ui.verify_fixture(date)
    ui.updater(width, height, observe_offer=new_preview_offer_observer())
    end = time.monotonic() + 120
    while time.monotonic() < end and ui.installed_identity()[0] != args.target_build + 3:
        time.sleep(1)
    require(ui.installed_identity() == (args.target_build + 3, uid), "Unexpected target version or UID changed")
    require(ui.first_install_time() == original_install, "Original install time changed")
    ui.assert_installed_bytes(args.target_sha256)
    ui.open_install_success()
    ui.reset_activity()
    ui.verify_fixture(date)
    print("Verified native signed OTA, exact installed base, original UID/install time, and retained calendar/language", flush=True)
    no_engine()
    if ota_only(args):
        print(f"PASS {args.profile}: actual signed Normal1223 to Normal1224 OTA, retained calendar/language/UID/install time; no engine or model install or guide search performed. Emulator only.", flush=True)
        return
    choose_engine(width, height)
    offline_ask(width, height)
    require(ui.installed_identity() == (args.target_build + 3, uid), "Base identity changed during engine flow")
    require(ui.first_install_time() == original_install, "Base install time changed during engine flow")
    ui.assert_installed_bytes(args.target_sha256)
    verify_engine_bytes()
    ui.reset_activity()
    ui.verify_fixture(date)
    print(f"PASS {args.profile}: actual signed normal OTA, retained calendar/language/UID/install time, independent engine/model consent and disconnected main Ask. Emulator only.", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--step", choices=["preflight", "ui"], required=True)
    parser.add_argument("--profile", choices=["phone", "tablet"], default="phone")
    parser.add_argument("--mode", choices=["full", "ota_only"], default="full")
    parser.add_argument("--assets", type=Path, required=True)
    parser.add_argument("--baseline-build", type=int, required=True)
    parser.add_argument("--target-build", type=int, required=True)
    parser.add_argument("--baseline-sha256", required=True)
    parser.add_argument("--target-sha256", required=True)
    parser.add_argument("--target-source", required=True)
    args = parser.parse_args()
    require_pair(args)
    (preflight if args.step == "preflight" else exercise)(args)


if __name__ == "__main__":
    main()
