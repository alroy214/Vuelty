import pathlib
import re
import subprocess
import time
import xml.etree.ElementTree as ET

package = "com.vuelty.travel"
activity = package + "/.MainActivity"
trip = "Prague → Berlin"
destination = "Prague, Berlin"
old_apk = "preview-308-source/android/app/build/outputs/apk/debug/app-debug.apk"
new_apk = "android/app/build/outputs/apk/debug/app-debug.apk"
dump = "/sdcard/vuelty-upgrade-proof.xml"
launcher_recovered = False

def adb(*args, check=True):
    return subprocess.run(["adb", *args], capture_output=True,
                          text=True, timeout=25, check=check).stdout

def foreground():
    adb("shell", "am", "start", "-W", "-n", activity)

def dismiss_verified_launcher_anr(tree, xml):
    global launcher_recovered
    if launcher_recovered:
        return False
    nodes = [node for node in tree.iter("node") if node.get("package") == "android"]
    title = any(node.get("resource-id") == "android:id/alertTitle"
                and node.get("text") == "Pixel Launcher isn't responding" for node in nodes)
    close = next((node for node in nodes if node.get("resource-id") == "android:id/aerr_close"
                  and node.get("text") == "Close app" and node.get("clickable") == "true"), None)
    if not title or close is None:
        return False
    focus = adb("shell", "dumpsys", "window", "windows")
    if not any("mCurrentFocus" in line and "com.google.android.apps.nexuslauncher" in line
               for line in focus.splitlines()):
        return False
    launcher_recovered = True
    pathlib.Path("vuelty-upgrade-first-launcher-anr.xml").write_text(xml, encoding="utf-8")
    print("Recovered once from the verified system-owned Pixel Launcher ANR.", flush=True)
    click(close)
    foreground()
    return True

def wait_for(predicate, description):
    deadline = time.monotonic() + 75
    while time.monotonic() < deadline:
        try:
            result = adb("shell", "uiautomator", "dump", dump)
            if "dumped to" not in result:
                continue
            xml = adb("exec-out", "cat", dump)
            pathlib.Path("vuelty-upgrade-last-window.xml").write_text(xml, encoding="utf-8")
            tree = ET.fromstring(xml)
            if dismiss_verified_launcher_anr(tree, xml):
                continue
            nodes = [node for node in tree.iter("node") if node.get("package") == package]
            found = predicate(nodes)
            if found is not None and found is not False:
                return found
        except (subprocess.SubprocessError, ET.ParseError):
            time.sleep(1)
    raise AssertionError("Timed out waiting for " + description)

def node_by(nodes, attribute, value):
    return next((node for node in nodes if node.get(attribute) == value), None)

def click(node):
    bounds = [int(n) for n in re.findall(r"\d+", node.get("bounds", ""))]
    if len(bounds) != 4 or bounds[2] <= bounds[0] or bounds[3] <= bounds[1]:
        raise AssertionError("Visible UI control has no tappable bounds")
    adb("shell", "input", "tap", str((bounds[0] + bounds[2]) // 2),
        str((bounds[1] + bounds[3]) // 2))

def displays(nodes, text):
    # Compose can merge text from descendants of a clickable card.
    return any(text in node.get("text", "") for node in nodes)

def calendar(nodes):
    return displays(nodes, trip) and displays(nodes, "Sample itinerary")

def trip_card(nodes):
    return (displays(nodes, trip) and displays(nodes, destination)
            and node_by(nodes, "text", "Your trips") is not None)

assert adb("shell", "getprop", "ro.kernel.qemu").strip() == "1", "Requires a disposable emulator"
assert not adb("shell", "pm", "path", package, check=False).strip(), "Expected a clean emulator"
assert "Success" in adb("install", old_apk), "Could not install rebuilt Preview 308"
foreground()
button = wait_for(lambda nodes: node_by(nodes, "text", "Explore an optional sample trip"),
                  "Preview 308 sample-trip button")
click(button)
wait_for(calendar, "saved sample calendar in Preview 308")
adb("shell", "am", "force-stop", package)

# Do not clear data, uninstall, or apply a downgrade flag.
assert "Success" in adb("install", "-r", new_apk), "In-place APK replacement did not succeed"
foreground()
wait_for(calendar, "previously selected calendar after upgrade")
adb("shell", "input", "keyevent", "KEYCODE_BACK")
wait_for(trip_card, "the same saved trip and destination after upgrade")
print("PASS: Preview 308 sample trip survives APK replacement and opens through the normal UI")
