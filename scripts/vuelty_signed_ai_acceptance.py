"""Exact signed Normal 1212 -> optional AI 1213 or 1214 production UI acceptance.
Run only on a disposable emulator after the owner-approved assets exist.
"""
import argparse
import json
import os
import re
import subprocess
import time
import zipfile
from pathlib import Path

from vuelty_preview_server_upgrade_preflight import DIGEST, FEED, ORIGIN, read, validate_asset, require
import vuelty_signed_server_upgrade_ui as ui

SIGNER = "5ed9ec9592fec30042bae9b576120d7052b0acdf487f5d33d40b97830fe440fa"
NORMAL = (1212, "normal", "main-preview-1212", "Vuelty-Preview-v0.3.0-build-1212.apk")
AI_TARGETS = {
    1213: (1213, "ai", "main-preview-ai-1213", "Vuelty-Preview-AI-v0.3.0-build-1213.apk"),
    1214: (1214, "ai", "main-preview-ai-1214", "Vuelty-Preview-AI-v0.3.0-build-1214.apk"),
}
PROMPT = "Reply with exactly this word and nothing else: VUELTY"


def exact_entry(releases, variant):
    build, _, tag, name = variant
    matches = [item for item in releases if isinstance(item, dict) and item.get("tag_name") == tag]
    require(len(matches) == 1, f"Missing or ambiguous {tag}")
    release = matches[0]
    require(release.get("draft") is False and release.get("prerelease") is True,
            f"{tag} is not a public Preview")
    assets = release.get("assets")
    require(isinstance(assets, list) and len(assets) <= 20 and all(isinstance(x, dict) for x in assets), "Invalid assets")
    apks = [x for x in assets if isinstance(x.get("name"), str) and x["name"].lower().endswith(".apk")]
    sums = [x for x in assets if x.get("name") == "SHA256SUMS.txt"]
    require(len(apks) == len(sums) == 1 and apks[0]["name"] == name, "Wrong canonical asset")
    for asset, bound in ((apks[0], 128 * 1024 * 1024), (sums[0], 8192)):
        require(type(asset.get("size")) is int and 0 < asset["size"] <= bound, "Invalid asset size")
        require(asset.get("browser_download_url") == ORIGIN + tag + "/" + asset["name"], "Unexpected asset origin")
    return build, "0.3.0", apks[0], sums[0]


def packaging(path, variant):
    badging = subprocess.check_output(["aapt", "dump", "badging", str(path)], text=True)
    require("application-debuggable" not in badging, "Debuggable APK is not eligible")
    tree = subprocess.check_output(["aapt", "dump", "xmltree", str(path), "AndroidManifest.xml"], text=True)
    marker = [block for block in re.findall(r"(?m)^ *E: meta-data[^\n]*\n((?:[ \t]*A:[^\n]*\n)*)", tree)
              if re.search(r'android:name(?:\([^)]*\))?="com\.vuelty\.travel\.LOCAL_TRAVEL_ENGINE"', block)]
    require(len(marker) == 1 and re.search(r'android:value(?:\([^)]*\))?="' + variant + r'"', marker[0]), "Wrong runtime marker")
    with zipfile.ZipFile(path) as archive:
        entries = archive.namelist()
    require(not any(n.lower().endswith((".litertlm", ".tflite", ".gguf", ".safetensors")) for n in entries), "Bundled model weights")
    if variant == "normal":
        require(not any("litertlm" in n.lower() for n in entries), "Normal APK contains engine")
    else:
        require("lib/arm64-v8a/liblitertlm_jni.so" in entries, "AI APK missing ARM64 engine")
    return path.stat().st_size


def preflight(args):
    ai = AI_TARGETS[args.target_build]
    entries = json.loads(read(FEED, 2 * 1024 * 1024))
    require(isinstance(entries, list) and len(entries) <= 20, "Invalid public feed")
    for item in entries:
        if isinstance(item, dict) and item.get("draft") is False and item.get("prerelease") is True:
            match = re.fullmatch(r"main-preview-(ai-)?([1-9][0-9]{0,8})", str(item.get("tag_name", "")))
            if match:
                require(int(match[2]) <= (ai[0] if match[1] else NORMAL[0]), "A newer public offer exists")
    args.assets.mkdir(parents=True, exist_ok=False)
    sizes = []
    for variant, pin in ((NORMAL, args.normal_sha256), (ai, args.ai_sha256)):
        validate_asset(exact_entry(entries, variant), pin, SIGNER, args.assets)
        sizes.append(packaging(args.assets / variant[3], variant[1]))
    require(sizes[1] > sizes[0], "Expected separate larger AI runtime APK")
    print(f"Verified signed normal 1212: {sizes[0]} bytes; AI {ai[0]}: {sizes[1]} bytes; delta: {sizes[1]-sizes[0]} bytes. No bundled weights.", flush=True)


def open_ask():
    # A relaunch can restore the selected trip calendar rather than the list.
    ui.visible(ui.TRIP)
    where = ui.wait("saved trip home or active trip Ask", lambda root: (
        "ask" if ui.find(root, "Ask Vuelty") is not None else
        "home" if ui.find(root, ui.SETTINGS) is not None else None))
    if where == "home":
        ui.tap(ui.visible(ui.TRIP))
    ui.tap(ui.visible("Ask Vuelty"))
    ui.visible("What would you like to do?")


def make_minimal_ask_trip(width, height):
    # Only real synthetic trip context needed by main Ask; no dated event or language setup.
    ui.open_empty_settings()
    ui.tap(ui.visible("Done"))
    ui.tap(ui.visible("Create a trip"))
    ui.visible("Plan your trip")
    ui.edit("Destinations", "Kyoto")
    ui.edit("Trip name", ui.TRIP)
    ui.tap(ui.search_scroll("Open trip calendar", width, height))
    ui.visible(ui.TRIP)


def engine_update(width, height):
    ui.tap(ui.search_scroll("Install on-device AI engine", width, height))
    ui.tap(ui.search_scroll("Check for updates", width, height))
    def check_result(root):
        offer = ui.unique(n for n in root.iter("node") if n.get("package") == ui.PACKAGE and re.fullmatch(r"Preview .+ is available\.", n.get("text", "")))
        if offer is not None:
            return "offer"
        if ui.find(root, "Could not check for updates. Try again.") is not None:
            return "unavailable"
        return None

    result = ui.wait("explicit AI Preview offer or check error", check_result)
    if result == "unavailable":
        print("Explicit update check reported Unavailable; retrying once via the app", flush=True)
        ui.tap(ui.visible("Check for updates"))
        ui.wait("explicit AI Preview offer after one retry", lambda root: check_result(root) == "offer" or None)
    ui.tap(ui.search_scroll("Download and verify", width, height))
    ui.visible("The update was downloaded and verified.", timeout=240)
    ui.tap(ui.search_scroll("Install update", width, height))
    ui.tap(ui.visible("Allow from this source", "com.android.settings"))
    ui.key("KEYCODE_BACK")
    ui.tap(ui.search_scroll("Install update", width, height))
    allowed = {"com.google.android.packageinstaller", "com.android.packageinstaller"}
    ui.tap(ui.wait("Android Package Installer Update", lambda root: ui.unique(n for n in root.iter("node") if n.get("package") in allowed and n.get("text") == "Update" and n.get("enabled") == "true")))


def default_network_state(output):
    # Android ConnectivityService reports exactly one system default network line.
    # A numeric network ID means present, and any missing/ambiguous format is unknown.
    lines = re.findall(r"(?im)^[ \t]*Active default network:[ \t]*([^\r\n]*)", output)
    if len(lines) != 1:
        return "UNKNOWN"
    value = lines[0].strip().lower()
    if value in {"none", "null"}:
        return "ABSENT"
    if re.fullmatch(r"[0-9]+", value):
        return "PRESENT"
    return "UNKNOWN"


def offline_state():
    airplane = ui.shell("settings", "get", "global", "airplane_mode_on").strip()
    airplane = {"1": "ON", "0": "OFF"}.get(airplane, "UNKNOWN")
    return airplane, default_network_state(ui.shell("dumpsys", "connectivity"))


def report_offline_state(stage, state):
    # Never print raw dumps, network ID, IP, SSID, or account information.
    print(f"Offline proof {stage}: airplane={state[0]} default={state[1]}", flush=True)


def wait_disconnected(timeout=60):
    # Radio/default-network callbacks are asynchronous; toggles alone are not proof.
    deadline = time.monotonic() + timeout
    previous = None
    stable = 0
    while time.monotonic() < deadline:
        state = offline_state()
        if state != previous:
            report_offline_state("settling", state)
        previous = state
        stable = stable + 1 if state == ("ON", "ABSENT") else 0
        if stable >= 2:
            return
        time.sleep(2)
    require(False, "Cannot prove default network is disconnected within bounded wait")


def assert_disconnected(stage):
    state = offline_state()
    report_offline_state(stage, state)
    require(state == ("ON", "ABSENT"), "Connectivity changed or could not be proven disconnected")


def offline_prompt(width, height):
    ui.shell("cmd", "connectivity", "airplane-mode", "enable")
    ui.shell("svc", "wifi", "disable")
    ui.shell("svc", "data", "disable")
    wait_disconnected()
    ui.reset_activity()
    open_ask()
    entry = ui.wait("Ask editable field", lambda root: ui.unique(n for n in root.iter("node") if n.get("package") == ui.PACKAGE and n.get("class") == "android.widget.EditText"))
    ui.tap(entry)
    ui.shell("input", "text", PROMPT.replace(" ", "%s"))
    ui.hide_keyboard()
    ui.visible(PROMPT)
    def answer(root):
        return ui.unique(n for n in root.iter("node") if n.get("package") == ui.PACKAGE and n.get("class") != "android.widget.EditText" and n.get("text", "").strip() == "VUELTY")
    require(answer(ui.snapshot()) is None, "Diagnostic output already present before Send")
    send = ui.search_scroll("Send", width, height)
    assert_disconnected("before-send")
    ui.tap(send)
    ui.wait("main Ask offline diagnostic response", answer, timeout=360)
    assert_disconnected("after-answer")


def verify_model_and_offline(width, height):
    ui.tap(ui.search_scroll("On-device model", width, height))
    download = ui.search_scroll("Download Qwen", width, height)
    require(download.get("enabled") == "true", "Optional weight download not available")
    require(ui.find(ui.snapshot(), "Remove Qwen file") is None, "Unexpected preinstalled model")
    ui.tap(download)
    remove = ui.visible("Remove Qwen file", timeout=720)
    require(remove.get("enabled") == "true", "Model download did not reach verified state")
    offline_prompt(width, height)


def wait_online_network_ready(timeout=60):
    # Android boot completion is not proof that an active default network exists.
    # Observe only: never enable a radio, rewrite DNS, or print raw connectivity.
    deadline = time.monotonic() + timeout
    previous = None
    stable = 0
    while time.monotonic() < deadline:
        state = offline_state()
        if state != previous:
            print(f"Online preflight network: airplane={state[0]} default={state[1]}", flush=True)
        previous = state
        stable = stable + 1 if state == ("OFF", "PRESENT") else 0
        if stable >= 2:
            return
        time.sleep(2)
    require(False, "Active default network required; emulator network readiness not proven")


def clean_ai_tablet(args, ai, width, height):
    require(args.profile == "tablet" and ai[0] == 1214, "Clean signed diagnostic is restricted to tablet 1214")
    wait_online_network_ready()
    # Install verified target directly on a clean disposable emulator; this is not an updater test.
    require("Success" in ui.adb("install", str(args.assets / ai[3])), "Clean AI installation failed")
    require(ui.installed_identity()[0] == ai[0] + 3, "Unexpected clean AI version")
    ui.assert_installed_bytes(args.ai_sha256)
    print("VERIFIED tablet: clean signed 1214 AI installed; OTA not tested; exact APK bytes", flush=True)
    ui.launch()
    make_minimal_ask_trip(width, height)
    ui.reset_activity()
    open_ask()
    verify_model_and_offline(width, height)
    ui.reset_activity()
    open_ask()
    print("PASS tablet clean_ai_only: exact signed AI 1214 clean install, chosen Qwen download and one disconnected main Ask prompt passed; OTA, retention, physical device and online consent not tested.", flush=True)


def exercise(args):
    ai = AI_TARGETS[args.target_build]
    require(ui.shell("getprop", "ro.kernel.qemu").strip() == "1", "Disposable emulator required")
    require("arm64-v8a" in ui.shell("getprop", "ro.product.cpu.abilist").strip().split(","), "ARM64 support required")
    require(not ui.shell("pm", "list", "packages", ui.PACKAGE).strip(), "Expected clean emulator")
    normal = args.assets / NORMAL[3]
    require(ui.digest(normal) == args.normal_sha256, "Baseline digest mismatch")
    require(ui.digest(args.assets / ai[3]) == args.ai_sha256, "AI preflight asset digest mismatch")
    width, height, density = ui.display_profile(args.profile)
    ui.shell("wm", "size", f"{width}x{height}")
    ui.shell("wm", "density", str(density))
    ui.assert_effective_display("size", f"{width}x{height}")
    ui.assert_effective_display("density", str(density))
    if args.scope == "clean_ai_only":
        clean_ai_tablet(args, ai, width, height)
        return
    if args.scope == "ai_only" and args.profile == "tablet" and ai[0] == 1214 and os.environ.get("DEVICE_SCOPE") == "tablet_only":
        wait_online_network_ready()
    require("Success" in ui.adb("install", str(normal)), "Only normal baseline installation failed")
    version, uid = ui.installed_identity()
    require(version == NORMAL[0] + 3, "Unexpected baseline version")
    original_install = ui.first_install_time()
    ui.assert_installed_bytes(args.normal_sha256)
    ui.launch()
    if args.scope == "full_retention":
        date = ui.make_fixture(width, height)
        ui.reset_activity()
        ui.verify_fixture(date)
    else:
        make_minimal_ask_trip(width, height)
        ui.reset_activity()
    open_ask()
    engine_update(width, height)
    end = time.monotonic() + 120
    while time.monotonic() < end and ui.installed_identity()[0] != ai[0] + 3:
        time.sleep(1)
    require(ui.installed_identity() == (ai[0] + 3, uid), "Wrong AI version or changed UID")
    require(ui.first_install_time() == original_install, "Original install time changed")
    path = ui.shell("pm", "path", ui.PACKAGE).strip()
    require(re.fullmatch(r"package:/data/app/[^\n]+/base\.apk", path), "Unexpected installed APK path")
    local = args.assets / "installed-ai.apk"
    try:
        ui.adb("pull", path.removeprefix("package:"), str(local))
        require(ui.digest(local) == args.ai_sha256, "Installed AI APK digest mismatch")
    finally:
        local.unlink(missing_ok=True)
    print(f"VERIFIED {args.profile}: actual {ai[0]} AI installed, unchanged UID and firstInstallTime, exact APK bytes", flush=True)
    ui.open_install_success()
    ui.reset_activity()
    if args.scope == "full_retention":
        ui.verify_fixture(date)
    open_ask()
    verify_model_and_offline(width, height)
    ui.reset_activity()
    if args.scope == "full_retention":
        ui.verify_fixture(date)
        retention = "full dated-event and language fixture retained"
    else:
        open_ask()
        retention = "minimal synthetic trip/main Ask reopened; dated-event and language retention not tested"
    print(f"PASS {args.profile} {args.scope}: exact signed Normal->AI via explicit in-app selection, {retention}, chosen Qwen download and one disconnected main Ask prompt passed; physical-device and online consent acceptance remain separate.", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--step", choices=["preflight", "ui"], required=True)
    parser.add_argument("--profile", choices=["phone", "tablet"], default="phone")
    parser.add_argument("--scope", choices=["full_retention", "ai_only", "clean_ai_only"], default="full_retention")
    parser.add_argument("--target-build", type=int, choices=sorted(AI_TARGETS), required=True)
    parser.add_argument("--assets", type=Path, required=True)
    parser.add_argument("--normal-sha256", required=True)
    parser.add_argument("--ai-sha256", required=True)
    args = parser.parse_args()
    require(all(DIGEST.fullmatch(pin) for pin in (args.normal_sha256, args.ai_sha256)) and args.normal_sha256 != args.ai_sha256, "Independent signed APK digests required")
    (preflight if args.step == "preflight" else exercise)(args)


if __name__ == "__main__":
    main()
