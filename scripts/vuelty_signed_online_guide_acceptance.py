#!/usr/bin/env python3
"""Exact signed Normal 1221, disposable native online-guide QA only.
No account, external article, model, engine or production changes. Offline stages
prove no external traffic is possible, not absence of attempted local calls.
"""
import argparse
import json
import re
from pathlib import Path

import vuelty_signed_server_upgrade_ui as ui
from vuelty_signed_ai_acceptance import (SIGNER, assert_disconnected, exact_entry,
    offline_state, open_ask, packaging, wait_disconnected, wait_online_network_ready)
from vuelty_signed_standalone_acceptance import exact_public_release, no_engine, normal
from vuelty_preview_server_upgrade_preflight import FEED, read, require, validate_asset

BUILD = 1221
SOURCE = "81da3df830803fd9fa7fd041ffcd25a9205caf6b"
APK_SHA = "c49aa7d262044dbc9fac4c9e5bef881afa6b265464ca832043603162f0c90887"
MAX_APK_BYTES = 128 * 1024 * 1024
SIZE_RECEIPT = "verified-apk-size.txt"
CITY = "Kyoto"
OPEN_GUIDE = "Find things to do"
CONSENT = "Search online for activities"
INTRO = "Browse ideas for Kyoto. This won’t change your calendar."
RESULT = "Choose the guide that matches Kyoto"
UNAVAILABLE = "Couldn’t reach the travel guide. Try again."
NO_DESTINATION = "No travel guide matched Kyoto. Try the city name."


def preflight(assets):
    feed = json.loads(read(FEED, 2 * 1024 * 1024))
    require(isinstance(feed, list) and len(feed) <= 20, "Invalid public release feed")
    variant = normal(BUILD)
    require(exact_public_release(feed, variant[2]).get("target_commitish") == SOURCE, "Wrong immutable signed source")
    entry = exact_entry(feed, variant)
    size = entry[2]["size"]
    require(type(size) is int and 0 < size <= MAX_APK_BYTES, "Invalid canonical release APK size")
    assets.mkdir(parents=True, exist_ok=False)
    validate_asset(entry, APK_SHA, SIGNER, assets)
    require(packaging(assets / variant[3], "normal") == size, "Exact canonical slim APK byte count required")
    with (assets / SIZE_RECEIPT).open("x", encoding="ascii") as out:
        out.write(str(size) + "\n")
    print(f"Exact public Normal1221, official cert, source, code1224, digest and engine/model-free package verified: {size} bytes", flush=True)


def verified_apk(assets):
    with (assets / SIZE_RECEIPT).open("rb") as receipt:
        size_text = receipt.read(11)
    require(re.fullmatch(rb"[1-9][0-9]{0,8}\n", size_text) is not None, "Missing or invalid preflight size receipt")
    size = int(size_text)
    require(0 < size <= MAX_APK_BYTES, "Preflight APK size out of bounds")
    apk = assets / normal(BUILD)[3]
    require(apk.stat().st_size == size and ui.digest(apk) == APK_SHA, "Preflight APK changed")
    return apk


def guide_state(root):
    # Only exact reviewed app semantics; no raw DOM, URLs or exception payloads.
    if ui.find(root, UNAVAILABLE) is not None:
        return "UNAVAILABLE"
    if ui.find(root, NO_DESTINATION) is not None:
        return "NO_RESULT"
    if ui.find(root, RESULT) is not None:
        return "RESULT" if ui.find(root, CITY) is not None else "PARTIAL_RESULT"
    if ui.find(root, INTRO) is not None and ui.find(root, CONSENT) is not None:
        return "CONSENT_PENDING"
    return "OTHER"


def require_pending(root):
    require(guide_state(root) == "CONSENT_PENDING", "Exact consent state without result required")


def open_pending_guide(width, height):
    open_ask()
    ui.tap(ui.search_scroll(OPEN_GUIDE, width, height))
    ui.wait("guide intro and explicit consent action", lambda root: True if guide_state(root) == "CONSENT_PENDING" else None)
    require_pending(ui.snapshot())


def dismiss_without_search():
    # Back dismisses the native sheet; no search, browser or article action.
    ui.key("KEYCODE_BACK")
    ui.wait("returned to calendar without guide result", lambda root: True if
        ui.find(root, "Add event") is not None and ui.find(root, CONSENT) is None and ui.find(root, RESULT) is None else None)


def observe_result(root):
    state = guide_state(root)
    if state in {"UNAVAILABLE", "NO_RESULT"}:
        raise AssertionError("Guide terminal UI: " + state)
    return True if state == "RESULT" else None


def reopen_pending_online(width, height):
    # Reopen while still disconnected; the exact same pending card must remain
    # after connectivity returns, before the only explicit search tap.
    open_pending_guide(width, height)
    assert_disconnected("guide-reopened-before-network")
    require_pending(ui.snapshot())
    # Re-enable connectivity on this disposable emulator only. Never a user's radio.
    ui.shell("cmd", "connectivity", "airplane-mode", "disable")
    ui.shell("svc", "wifi", "enable")
    ui.shell("svc", "data", "enable")
    wait_online_network_ready()
    require(offline_state() == ("OFF", "PRESENT"), "Active network required before consent")
    require_pending(ui.snapshot())


CREATE_TRIP = "Create a trip"
TRIP_EDITOR = "Plan your trip"
LAUNCHER_ANR = "Pixel Launcher isn't responding"
SYSTEM_WINDOWS = {"android", "com.android.settings", "com.google.android.packageinstaller",
                  "com.android.packageinstaller", "com.android.permissioncontroller",
                  "com.google.android.permissioncontroller"}


def exact_clickable(root, label, width, height, package=ui.PACKAGE):
    node = ui.find(root, label, package)
    if node is None or ui.visible_bounds(node, width, height) is None:
        return None
    parents = {child: parent for parent in root.iter() for child in parent}
    while node is not None and node.get("package") == package and node.get("enabled") == "true":
        if node.get("clickable") == "true" and ui.visible_bounds(node, width, height) is not None:
            return node
        node = parents.get(node)
    return None


def create_entry_state(root, width, height):
    # System windows dominate stale app semantics, including disabled overlays.
    if ui.visible_bounds(ui.find(root, LAUNCHER_ANR, "android"), width, height, require_enabled=False) is not None:
        return "ANR", exact_clickable(root, "Wait", width, height, "android")
    if any(n.get("package") in SYSTEM_WINDOWS and ui.visible_bounds(n, width, height, require_enabled=False) is not None
           for n in root.iter("node")):
        return "APP_OTHER", None
    if ui.visible_bounds(ui.find(root, TRIP_EDITOR), width, height) is not None:
        return "EDITOR", None
    node = exact_clickable(root, CREATE_TRIP, width, height)
    if ui.find(root, ui.SETTINGS) is not None and node is not None:
        return "HOME", node
    return "APP_OTHER", None


def open_fixture_editor(width, height):
    last = None
    def observe(root):
        nonlocal last
        state, node = create_entry_state(root, width, height)
        if state != last:
            print(f"Guide fixture entry: {state}", flush=True)
            last = state
        return state, node

    def ready(root):
        state, node = observe(root)
        if state == "EDITOR":
            raise AssertionError("Editor already open before fixture Create tap")
        return (state, node) if state in {"HOME", "ANR"} else None

    state, node = ui.wait("enabled visible Create or exact launcher ANR", ready)
    if state == "ANR":
        require(node is not None, "Exact enabled launcher Wait unavailable")
        ui.tap(node)
        ui.launch()
        state, node = ui.wait("enabled visible Create after bounded launcher recovery", ready)
    require(state == "HOME" and node is not None, "Repeated launcher ANR or no exact Create")
    ui.tap(node)  # One app Create tap; never re-tap if transition fails.

    def entered(root):
        state, _ = observe(root)
        if state == "ANR":
            raise AssertionError("Launcher ANR after fixture Create; no retap")
        return True if state == "EDITOR" else None

    ui.wait("fixture editor after one validated Create tap", entered)


def exercise(assets, profile):
    require(ui.shell("getprop", "ro.kernel.qemu").strip() == "1", "Disposable emulator required")
    require(not ui.shell("pm", "list", "packages", ui.PACKAGE).strip(), "Clean app required")
    no_engine()
    apk = verified_apk(assets)
    width, height, density = ui.display_profile(profile)
    ui.shell("wm", "size", f"{width}x{height}")
    ui.shell("wm", "density", str(density))
    ui.assert_effective_display("size", f"{width}x{height}")
    ui.assert_effective_display("density", str(density))
    wait_online_network_ready()
    # Run local fixture and withhold/dismiss phases physically disconnected.
    ui.shell("cmd", "connectivity", "airplane-mode", "enable")
    ui.shell("svc", "wifi", "disable")
    ui.shell("svc", "data", "disable")
    wait_disconnected()
    require("Success" in ui.adb("install", str(apk)), "Signed target-only install failed")
    identity = ui.installed_identity()
    require(identity[0] == BUILD + 3, "Wrong installed version")
    installed_at = ui.first_install_time()
    ui.assert_installed_bytes(APK_SHA)
    ui.launch()
    date = ui.make_fixture(width, height, open_editor=open_fixture_editor)  # Existing fixed Kyoto fixture.
    ui.verify_fixture(date)
    open_pending_guide(width, height)
    assert_disconnected("guide-withheld")
    require_pending(ui.snapshot())
    dismiss_without_search()
    assert_disconnected("guide-dismissed")
    ui.reset_activity()
    ui.verify_fixture(date)
    assert_disconnected("guide-local-calendar-retained")
    print("Withheld and dismissed guide UI while no active default network; local calendar retained. No inference about attempted local network calls.", flush=True)
    reopen_pending_online(width, height)
    ui.search_scroll(CONSENT, width, height)
    require_pending(ui.snapshot())
    # Re-observe exact visible app-only action; no coordinate guess.
    ui.tap(ui.search_scroll(CONSENT, width, height))
    print("One explicit public-city guide-search tap sent", flush=True)
    ui.wait("actual Kyoto guide search result", observe_result, timeout=30)
    require(guide_state(ui.snapshot()) == "RESULT", "Exact guide result state required")
    # Never tap a result/article; end with source result + unchanged local data.
    ui.search_scroll(CITY, width, height)  # Visibility only, no click.
    require(guide_state(ui.snapshot()) == "RESULT", "Guide result must remain on app screen")
    print("Exact public Kyoto guide result visible; article/listing was not opened", flush=True)
    dismiss_without_search()
    ui.reset_activity()
    ui.verify_fixture(date)
    require(ui.installed_identity() == identity and ui.first_install_time() == installed_at, "Installed identity changed")
    ui.assert_installed_bytes(APK_SHA)
    no_engine()
    print(f"PASS {profile}: official signed Normal1221 native guide result after one explicit tap; withheld/dismissed offline; retained local fixture. Emulator only. No packet-level pre-consent call-count proof.", flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--step", choices=("preflight", "ui"), required=True)
    parser.add_argument("--assets", type=Path, required=True)
    parser.add_argument("--profile", choices=("phone", "tablet"))
    args = parser.parse_args()
    if args.step == "preflight":
        preflight(args.assets)
    else:
        require(args.profile in {"phone", "tablet"}, "Exact disposable profile required")
        exercise(args.assets, args.profile)


if __name__ == "__main__":
    main()
