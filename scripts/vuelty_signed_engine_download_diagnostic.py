#!/usr/bin/env python3
"""Diagnose one engine download on an unpublished, officially signed normal app.
Disposable emulator only. No OTA, publication, engine install, model download or IPC.
"""
import argparse
import json
import re
import subprocess
from pathlib import Path

import vuelty_signed_server_upgrade_ui as ui
from vuelty_signed_ai_acceptance import SIGNER, packaging, wait_online_network_ready
from vuelty_signed_standalone_acceptance import check_engine_release, no_engine, wait_engine_ready
from vuelty_preview_server_upgrade_preflight import DIGEST, FEED, read, require

PHASE = ("BASE_GATE|STAGE_PATH|STAGE_STORAGE|ASSET_URI|CONNECT_RESPONSE|HTTP_RESPONSE|REDIRECT|"
         "RESPONSE_HEADERS|BODY_OPEN|TEMP_PATH|TEMP_CREATE|BODY_READ|BODY_WRITE|BODY_LENGTH_DIGEST|"
         "FSYNC|READ_ONLY|SLOT_ACQUIRE|ARCHIVE_QUALIFICATION|PUBLISH_LINK|PUBLISH_MOVE|CLEANUP")
CATEGORY = ("REJECTED|CANCELLED|DEADLINE|DNS|CONNECTION|SOCKET_TIMEOUT|TLS|HTTP_PROTOCOL|"
            "FILESYSTEM|SECURITY|IO|OTHER")
EVIDENCE = "NO_BYTES|FIRST_BYTES|ALL_BYTES|DIGEST_VERIFIED|ARCHIVE_VERIFIED|LINK_CREATED|FINAL_PUBLISHED"
ARCHIVE = ("PRECONDITIONS|BASE_IDENTITY|PATH_AND_SIZE|DIGEST|PACKAGE_PARSE|MANIFEST_SCOPE|"
           "APK_OR_SERVICE_TRUST|CURRENT_FENCE|FINAL_DIGEST")
ARCHIVE_CATEGORY = "REJECTED|PACKAGE_LOOKUP|IO|CRYPTO|RUNTIME"
FIXED = re.compile(rf"(?:phase=(?:{PHASE}) category=(?:{CATEGORY}) evidence=(?:{EVIDENCE})|"
                   rf"archive=(?:{ARCHIVE}) category=(?:{ARCHIVE_CATEGORY}))")


def fixed_lines(raw):
    # Never emit raw logcat, unknown tokens, URLs, file paths or exception strings.
    return tuple(dict.fromkeys(line for line in raw.splitlines() if FIXED.fullmatch(line)))


def validate_candidate(directory, build, sha):
    require(1215 < build < 1000000000 and DIGEST.fullmatch(sha), "Exact distinct diagnostic candidate required")
    name = f"Vuelty-Preview-v0.3.0-build-{build}.apk"
    apk = directory / name
    sums = directory / "SHA256SUMS.txt"
    require(directory.is_dir() and not directory.is_symlink(), "Expected exact artifact directory")
    require({p.name for p in directory.iterdir()} == {name, sums.name}, "Unexpected signed artifact files")
    require(all(p.is_file() and not p.is_symlink() for p in (apk, sums)), "Invalid artifact files")
    require(0 < apk.stat().st_size <= 128 * 1024 * 1024, "Invalid signed APK size")
    require(sums.stat().st_size <= 256 and sums.read_bytes() == f"{sha}  {name}\n".encode("ascii"), "Wrong canonical checksum")
    require(ui.digest(apk) == sha, "Unexpected signed APK bytes")
    cert = subprocess.check_output(["apksigner", "verify", "--verbose", "--print-certs", str(apk)], text=True)
    pins = re.findall(r"(?m)^Signer #[0-9]+ certificate SHA-256 digest: ([a-fA-F0-9]{64})$", cert)
    require(len(pins) == 1 and pins[0].lower() == SIGNER
            and "Verified using v2 scheme (APK Signature Scheme v2): true" in cert.splitlines(), "Wrong official signer")
    badging = subprocess.check_output(["aapt", "dump", "badging", str(apk)], text=True)
    expected = f"package: name='{ui.PACKAGE}' versionCode='{build + 3}' versionName='0.3.0-preview'"
    require(len([line for line in badging.splitlines() if line.startswith(expected)]) == 1, "Wrong candidate package or version")
    size = packaging(apk, "normal")
    print(f"Verified unpublished official normal candidate: {size} bytes", flush=True)
    return apk


def diagnostic_log():
    try:
        rows = fixed_lines(ui.adb("logcat", "-d", "-v", "raw", "-s", "VueltyEngineDownload:W", "*:S"))
    except Exception:
        print("Fixed engine diagnostic unavailable", flush=True)
        return
    if not rows:
        print("No fixed engine diagnostic observed", flush=True)
    for row in rows[:16]:
        print(f"Engine fixed witness: {row}", flush=True)


def exercise(args):
    require(ui.shell("getprop", "ro.kernel.qemu").strip() == "1", "Disposable emulator required")
    require(not ui.shell("pm", "list", "packages", ui.PACKAGE).strip(), "Clean device required")
    no_engine()
    apk = args.assets / f"Vuelty-Preview-v0.3.0-build-{args.build}.apk"
    require(ui.digest(apk) == args.apk_sha256, "Diagnostic APK bytes changed after independently verified preflight")
    width, height, density = ui.display_profile("tablet")
    ui.shell("wm", "size", f"{width}x{height}")
    ui.shell("wm", "density", str(density))
    ui.assert_effective_display("size", f"{width}x{height}")
    ui.assert_effective_display("density", str(density))
    wait_online_network_ready()
    require("Success" in ui.adb("install", str(apk)), "Diagnostic base install failed")
    require(ui.installed_identity()[0] == args.build + 3, "Wrong diagnostic base version")
    ui.assert_installed_bytes(args.apk_sha256)
    ui.launch()
    ui.open_empty_settings()
    ui.tap(ui.search_scroll("On-device model", width, height))
    ui.visible("AI & offline")
    ui.search_scroll("On-device engine", width, height)
    ui.search_scroll("Engine available.", width, height)
    no_engine()
    action = ui.wait("explicit engine download button", lambda root: ui.unique(n for n in root.iter("node")
        if n.get("package") == ui.PACKAGE and n.get("enabled") == "true" and re.fullmatch(r"Download engine \(.*\)", n.get("text", ""))))
    # Only one actual app download. No install, Qwen, Ask or updater tap.
    ui.tap(action)
    try:
        wait_engine_ready(unpublished_diagnostic=True)
    finally:
        diagnostic_log()
        no_engine()
    print("PASS: engine download verified-ready; engine remained NOT_INSTALLED. Diagnostic only, not OTA or Ask proof.", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--step", choices=["preflight", "ui"], required=True)
    parser.add_argument("--assets", type=Path, required=True)
    parser.add_argument("--build", type=int, required=True)
    parser.add_argument("--apk-sha256", required=True)
    args = parser.parse_args()
    require(1215 < args.build < 1000000000 and DIGEST.fullmatch(args.apk_sha256), "Exact diagnostic candidate required")
    if args.step == "preflight":
        validate_candidate(args.assets, args.build, args.apk_sha256)
        feed = json.loads(read(FEED, 2 * 1024 * 1024))
        require(isinstance(feed, list) and len(feed) <= 20, "Invalid public engine metadata")
        check_engine_release(feed)
        print("Verified immutable public engine-2 receipt; no engine bytes staged yet", flush=True)
    else:
        exercise(args)


if __name__ == "__main__":
    main()
