"""Drive the installed, production Preview updater on a disposable Android emulator."""
import argparse
import hashlib
import pathlib
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.vuelty.travel.preview"
BASE_BUILD = 1211
TARGET_BUILD = 1212
TRIP = "VueltyUpgradeFixture"
EVENT = "SignedUpgradeDatedPlan"
EVENT_START = "02:00"
EVENT_END = "03:00"
SETTINGS = "Language and appearance settings"
WINDOW = pathlib.Path("vuelty-signed-upgrade-last-window.xml")
DEVICE_XML = "/sdcard/vuelty-signed-upgrade-window.xml"
LAUNCHER_ANR_RECOVERED = False


def adb(*args):
    return subprocess.run(["adb", *args], check=True, capture_output=True, text=True, timeout=55).stdout


def shell(*args):
    return adb("shell", *args)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def snapshot():
    shell("rm", "-f", DEVICE_XML)
    shell("uiautomator", "dump", DEVICE_XML)
    xml = adb("exec-out", "cat", DEVICE_XML)
    root = ET.fromstring(xml)
    WINDOW.write_text(xml, encoding="utf-8")
    return root


def wait(label, predicate, timeout=40):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            root = snapshot()
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired, ET.ParseError):
            time.sleep(1)
            continue
        result = predicate(root)
        if result is not None:
            return result
        time.sleep(0.5)
    raise AssertionError(f"Timed out: {label}")


def unique(iterable):
    candidates = list(iterable)
    return candidates[0] if len(candidates) == 1 else None


def find(root, name, package=PACKAGE):
    nodes = [node for node in root.iter("node") if node.get("package") == package]
    by_text = [node for node in nodes if node.get("text") == name]
    if by_text:
        return unique(by_text)
    return unique(node for node in nodes if node.get("content-desc") == name)


def visible(name, package=PACKAGE, timeout=40):
    return wait(name, lambda root: find(root, name, package), timeout)


def point(node):
    x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", node.attrib["bounds"]))
    assert x2 > x1 and y2 > y1, node.attrib
    return str((x1 + x2) // 2), str((y1 + y2) // 2)


def tap(node):
    shell("input", "tap", *point(node))


def key(code):
    shell("input", "keyevent", code)


def hide_keyboard():
    if "mInputShown=true" in shell("dumpsys", "input_method"):
        key("KEYCODE_BACK")


def edit(label, value):
    def editable(root):
        matches = []
        for node in root.iter("node"):
            if node.get("package") != PACKAGE or node.get("class") != "android.widget.EditText":
                continue
            if label in (node.get("text"), node.get("content-desc"), node.get("hint")) or any(
                label in (child.get("text"), child.get("content-desc")) for child in node.iter("node")
            ):
                matches.append(node)
        return unique(matches)

    tap(wait(label, editable))
    shell("input", "text", value)
    hide_keyboard()
    visible(value)


def visible_bounds(node, width, height, *, require_enabled=True):
    if node is None or (require_enabled and node.get("enabled") != "true"):
        return None
    match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
    if match is None:
        return None
    x1, y1, x2, y2 = map(int, match.groups())
    return (x1, y1, x2, y2) if 0 <= x1 < x2 <= width and 0 <= y1 < y2 <= height else None


def search_scroll(name, width, height):
    # Compose can expose off-screen semantics with zero bounds. A label alone
    # is not a tappable control; scroll the real visible app and re-read it.
    for attempt in range(9):
        root = snapshot()
        # Check for system overlays BEFORE returning an app control or scrolling.
        # Even a disabled overlay can cover valid app coordinates.
        system_windows = {"android", "com.android.settings", "com.google.android.packageinstaller",
                          "com.android.packageinstaller", "com.android.permissioncontroller",
                          "com.google.android.permissioncontroller"}
        assert not any(n.get("package") in system_windows
                       and visible_bounds(n, width, height, require_enabled=False) is not None
                       for n in root.iter("node")), "Refusing app action in system install/permission window"
        node = find(root, name)
        if visible_bounds(node, width, height) is not None:
            return node
        if attempt == 8:
            break
        app_nodes = [n for n in root.iter("node") if n.get("package") == PACKAGE]
        assert any(visible_bounds(n, width, height) for n in app_nodes), "No visible Vuelty window to scroll"
        # These were the existing viewport-relative app/dialog coordinates. No
        # additional tap or guessed coordinate is allowed for the control itself.
        x = str(width // 2)
        shell("input", "swipe", x, str(height * 70 // 100), x, str(height * 40 // 100), "450")
    raise AssertionError(f"Not visible after bounded scrolling: {name}")


def installed_identity():
    status = shell("dumpsys", "package", PACKAGE)
    version = re.search(r"\bversionCode=(\d+)", status)
    uid = re.search(r"\b(?:userId|appId)=(\d+)", status)
    assert version and uid, "No installed package identity reported"
    return int(version[1]), int(uid[1])


def launch():
    shell("am", "start", "-W", "-n", PACKAGE + "/com.vuelty.travel.MainActivity")


def reset_activity():
    shell("am", "force-stop", PACKAGE)
    launch()


def selected_english(root):
    parents = {child: parent for parent in root.iter() for child in parent}
    selected = set()
    for label in root.iter("node"):
        if label.get("package") != PACKAGE or "English" not in (label.get("text"), label.get("content-desc")):
            continue
        node = label
        for _ in range(3):
            if node is None:
                break
            if node.get("selected") == "true" or node.get("checked") == "true":
                selected.add(node)
                break
            node = parents.get(node)
    return unique(selected)


def home_settings():
    # The active trip is persisted. Relaunch can restore its calendar, not the trip list.
    visible(TRIP)
    where = wait("saved trip list or restored calendar", lambda root: (
        "home" if find(root, SETTINGS) is not None else
        "calendar" if find(root, "Add event") is not None else None))
    if where == "calendar":
        key("KEYCODE_BACK")
    visible(TRIP)
    tap(visible(SETTINGS))
    visible("Language and appearance")


def verify_english_menu():
    # The selected language is now a popup picker, not an always-visible radio list.
    visible("App language")
    tap(visible("English"))
    wait("English selected in current language menu", selected_english)
    key("KEYCODE_BACK")
    visible("Language and appearance")


def jump_to_fixture_hour():
    # A clean signed 1212 calendar starts at 10:00. This picker is only
    # used to reveal the saved fixture, never to tap its creation grid.
    tap(visible("Jump to hour"))
    for _ in range(8):
        root = snapshot()
        assert find(root, "Jump to hour") is not None, "Hour-picker dialog is not visible"
        hour = find(root, EVENT_START)
        if hour is not None:
            tap(hour)
            return
        hours = unique(node for node in root.iter("node")
                       if node.get("package") == PACKAGE and node.get("scrollable") == "true")
        assert hours is not None, "Expected one visible hour-picker list"
        x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", hours.attrib["bounds"]))
        assert x2 > x1 and y2 > y1, hours.attrib
        x = str((x1 + x2) // 2)
        shell("input", "swipe", x, str(y1 + (y2-y1)//5),
              x, str(y1 + (y2-y1)*4//5), "450")
    raise AssertionError(f"Hour-picker option not found: {EVENT_START}")


def replace_fixture_time(old, new):
    # The actual signed editor exposes editable time fields, prefilled by
    # toolbar Add event with exact noon/13:00 values for the selected date.
    def field(root, value):
        if find(root, "Event editor") is None:
            return None
        return unique(node for node in root.iter("node")
                      if node.get("package") == PACKAGE
                      and node.get("class") == "android.widget.EditText"
                      and node.get("enabled") == "true" and node.get("text") == value)

    tap(wait(f"exact editable event time {old}", lambda root: field(root, old)))
    key("KEYCODE_MOVE_END")
    shell("input", "keyevent", *(["KEYCODE_DEL"] * len(old)))
    shell("input", "text", new)
    hide_keyboard()
    wait(f"exact edited event time {new}", lambda root: field(root, new))


def make_fixture(width, height, *, open_editor=None):
    if open_editor is None:
        tap(visible("Create a trip"))
        visible("Plan your trip")
    else:
        open_editor(width, height)
    edit("Destinations", "Kyoto")
    edit("Trip name", TRIP)
    tap(search_scroll("Open trip calendar", width, height))
    visible(TRIP)
    date = shell("date", "+%Y-%m-%d").strip()
    tap(visible("Add event"))
    visible("Event editor")
    visible(date)
    replace_fixture_time("12:00", EVENT_START)
    replace_fixture_time("13:00", EVENT_END)
    visible(date)
    visible(EVENT_START)
    visible(EVENT_END)
    edit("Title", EVENT)
    tap(search_scroll("Save event", width, height))
    visible("Add event")
    if find(snapshot(), EVENT) is None:
        jump_to_fixture_hour()
    visible(EVENT)
    verify_event_details(date)
    reset_activity()
    home_settings()
    visible("App language")
    tap(visible("Follow device"))
    tap(visible("English"))
    # Locale selection recreates the activity and dismisses Settings.
    home_settings()
    verify_english_menu()
    tap(visible("Done"))
    return date


def verify_event_details(date):
    tap(visible(EVENT))
    tap(visible("Edit"))
    visible("Event editor")
    visible(EVENT)
    visible(date)
    visible(EVENT_START)
    visible(EVENT_END)


def verify_fixture(date):
    home_settings()
    verify_english_menu()
    tap(visible("Done"))
    tap(visible(TRIP))
    verify_event_details(date)
    reset_activity()
    visible(TRIP)


def updater(width, height, open_settings=home_settings, *, observe_offer=None):
    open_settings()
    tap(search_scroll("Check for updates", width, height))
    def exact_offer(root):
        offer = unique(node for node in root.iter("node") if node.get("package") == PACKAGE
                       and re.fullmatch(r"Preview .+ is available\.", node.get("text", "")))
        if observe_offer is not None:
            observe_offer(root, offer is not None)
        return offer
    wait("new eligible Preview offer", exact_offer)
    tap(search_scroll("Download and verify", width, height))
    visible("The update was downloaded and verified.", timeout=180)
    tap(search_scroll("Install update", width, height))
    settings_pkg = "com.android.settings"
    permission = visible("Allow from this source", settings_pkg)
    tap(permission)
    key("KEYCODE_BACK")
    tap(search_scroll("Install update", width, height))
    allowed = {"com.google.android.packageinstaller", "com.android.packageinstaller"}
    prompt = wait("normal Android Package Installer Update confirmation", lambda root: unique(
        node for node in root.iter("node") if node.get("package") in allowed
        and node.get("text") == "Update" and node.get("enabled") == "true"))
    tap(prompt)


def open_install_success():
    # Both real signed installs showed this exact Android completion dialog.
    # Never close or accept unrelated system dialogs or infer success from a tap.
    def install_open(root):
        for package in ("com.google.android.packageinstaller", "com.android.packageinstaller"):
            if find(root, "Vuelty", package) is None or find(root, "App installed.", package) is None:
                continue
            button = find(root, "Open", package)
            if button is not None and button.get("enabled") == "true":
                return button
        return None

    tap(wait("Vuelty Android Package Installer success and enabled Open", install_open))
    wait("actual Vuelty home or restored calendar after Android Open", lambda root: (
        True if find(root, SETTINGS) is not None or find(root, "Add event") is not None else None))


def first_install_time():
    status = shell("dumpsys", "package", PACKAGE)
    match = re.search(r"^\s*firstInstallTime=(.+)$", status, re.MULTILINE)
    assert match, "No original firstInstallTime reported"
    return match[1].strip()


def assert_installed_bytes(expected_sha):
    path = shell("pm", "path", PACKAGE).strip()
    assert re.fullmatch(r"package:/data/app/[^\n]+/base\.apk", path), path
    installed = pathlib.Path("vuelty-installed-upgrade-target.apk")
    try:
        adb("pull", path.removeprefix("package:"), str(installed))
        assert digest(installed) == expected_sha, "Actually installed package differs from approved signed file"
    finally:
        installed.unlink(missing_ok=True)


def open_empty_settings():
    global LAUNCHER_ANR_RECOVERED
    # A focused updater acceptance does not depend on calendar or trip creation.
    # The previous phone run found an Android-only Pixel Launcher ANR, not Vuelty.
    where = wait("empty trip home or known emulator launcher ANR", lambda root: (
        "home" if find(root, SETTINGS) is not None else
        "launcher-anr" if find(root, "Pixel Launcher isn't responding", "android") is not None else None))
    if where == "launcher-anr":
        assert not LAUNCHER_ANR_RECOVERED, "Repeated Android Pixel Launcher ANR"
        LAUNCHER_ANR_RECOVERED = True
        print("Recover once from Android Pixel Launcher ANR", flush=True)
        tap(visible("Wait", "android"))
        launch()
    tap(visible(SETTINGS))
    visible("Language and appearance")


def make_updater_fixture():
    open_empty_settings()
    visible("App language")
    tap(visible("Follow device"))
    tap(visible("English"))
    # Both signed emulator artifacts returned to the trip home after selection.
    open_empty_settings()
    verify_english_menu()
    tap(visible("Done"))


def verify_updater_fixture():
    open_empty_settings()
    verify_english_menu()
    tap(visible("Done"))


def display_profile(profile):
    # Runner physical screen 320x640 clamps overrides above 1920px height.
    # 1440x1920 @240dpi is 960dp wide (expanded tablet); compact stays 1080x1920 @420dpi.
    return (1080, 1920, 420) if profile == "phone" else (1440, 1920, 240)


def assert_effective_display(kind, expected):
    # Android omits the override line when the effective value is already physical.
    deadline = time.monotonic() + 10
    report = ""
    while time.monotonic() < deadline:
        report = shell("wm", kind)
        override = re.search(rf"^Override {kind}:\s*(\S+)\s*$", report, re.MULTILINE)
        physical = re.search(rf"^Physical {kind}:\s*(\S+)\s*$", report, re.MULTILINE)
        effective = override or physical
        if effective is not None and effective.group(1) == expected:
            return
        time.sleep(0.5)
    raise AssertionError(f"Expected effective {kind} {expected}; reported {report!r}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--profile", choices=["phone", "tablet"], required=True)
    parser.add_argument("--scope", choices=["full_retention", "updater_only", "install_only"], default="full_retention")
    parser.add_argument("--baseline", type=pathlib.Path, required=True)
    parser.add_argument("--baseline-sha256", required=True)
    parser.add_argument("--target-sha256", required=True)
    args = parser.parse_args()
    assert all(re.fullmatch(r"[0-9a-f]{64}", value) for value in
               (args.baseline_sha256, args.target_sha256)), "Expected independent SHA-256 pins"
    assert args.baseline_sha256 != args.target_sha256, "Expected distinct signed APK bytes"
    assert shell("getprop", "ro.kernel.qemu").strip() == "1", "Requires disposable emulator"
    assert not shell("pm", "list", "packages", PACKAGE).strip(), "Expected clean emulator"
    assert digest(args.baseline) == args.baseline_sha256, "Unexpected baseline APK bytes"
    width, height, density = display_profile(args.profile)
    shell("wm", "size", f"{width}x{height}")
    shell("wm", "density", str(density))
    assert_effective_display("size", f"{width}x{height}")
    assert_effective_display("density", str(density))
    print(f"{args.profile}: {width}x{height} @ {density} dpi, Android {shell('getprop', 'ro.build.version.sdk').strip()}", flush=True)
    assert "Success" in adb("install", str(args.baseline)), "Baseline only install failed"
    version, uid = installed_identity()
    assert version == BASE_BUILD + 3, version
    original_install = first_install_time()
    assert_installed_bytes(args.baseline_sha256)
    launch()
    if args.scope == "full_retention":
        date = make_fixture(width, height)
        reset_activity()
        verify_fixture(date)
        updater(width, height)
    elif args.scope == "updater_only":
        make_updater_fixture()
        reset_activity()
        verify_updater_fixture()
        updater(width, height, open_empty_settings)
    else:
        print("INSTALL ONLY: no pre-upgrade language or calendar fixture", flush=True)
        updater(width, height, open_empty_settings)
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline and installed_identity()[0] != TARGET_BUILD + 3:
        time.sleep(1)
    assert installed_identity() == (TARGET_BUILD + 3, uid), "Wrong version or changed installed UID"
    assert first_install_time() == original_install, "Original install time changed"
    assert_installed_bytes(args.target_sha256)
    print(f"VERIFIED {args.profile}: exact 1212 installed, unchanged UID and firstInstallTime", flush=True)
    open_install_success()
    if args.scope == "full_retention":
        reset_activity()
        verify_fixture(date)
        reset_activity()
        verify_fixture(date)
        print(f"PASS {args.profile}: native public 1211→1212, unchanged uid {uid}, exact installed bytes and retained fixture")
    elif args.scope == "updater_only":
        reset_activity()
        verify_updater_fixture()
        reset_activity()
        verify_updater_fixture()
        print(f"PASS {args.profile} UPDATER ONLY: native public 1211→1212, unchanged uid {uid} and install time, exact installed bytes, retained language; calendar retention not tested")
    else:
        reset_activity()
        open_empty_settings()
        tap(visible("Done"))
        print(f"PASS {args.profile} INSTALL ONLY: native public 1211→1212, unchanged uid {uid} and install time, exact installed bytes, relaunched app; language and calendar retention not tested")


if __name__ == "__main__":
    main()
