"""Capture calendar rest / mid-swipe / after-swipe screenshots on an emulator.

Navigation is by visible text / Compose test-tag resource-id from the
uiautomator hierarchy, never by guessed coordinates for buttons. The only
fixed coordinates are the horizontal pager swipe itself.
Note: leaf XML elements are falsy, so every find() result is tested
with 'is not None', never by truthiness.
"""
import re
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

MODES = [
    ("grid", "Calendar"),
    ("agenda", "Agenda"),
    ("compact", "Compact"),
    ("long", "Multi-month"),
    ("day", "Day details"),
    ("month", "Month"),
]


def adb(*args, timeout=60):
    return subprocess.run(["adb", *args], capture_output=True, timeout=timeout)


def dump(name):
    adb("shell", "uiautomator", "dump", "/sdcard/window.xml")
    data = adb("exec-out", "cat", "/sdcard/window.xml").stdout
    with open(name, "wb") as fh:
        fh.write(data)
    try:
        return ET.fromstring(data)
    except ET.ParseError:
        print(f"dump {name}: unparseable ({len(data)} bytes)", flush=True)
        return None


def nodes(root):
    return list(root.iter("node")) if root is not None else []


def texts(root):
    return [n.get("text", "") for n in nodes(root) if n.get("text")]


def find(root, text=None, rid=None, contains=None):
    for n in nodes(root):
        if text is not None and n.get("text") == text:
            return n
        if rid is not None and rid in (n.get("resource-id") or ""):
            return n
        if contains is not None and contains in (n.get("text") or ""):
            return n
    return None


def tap(node, label):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds") or "")
    if not m:
        raise RuntimeError(f"no bounds for {label}: {node.get('bounds')}")
    x1, y1, x2, y2 = map(int, m.groups())
    x, y = (x1 + x2) // 2, (y1 + y2) // 2
    print(f"tap {label} at {x},{y} bounds={node.get('bounds')}", flush=True)
    adb("shell", "input", "tap", str(x), str(y))


def shot(name):
    data = adb("exec-out", "screencap", "-p", timeout=60).stdout
    with open(name, "wb") as fh:
        fh.write(data)
    print(f"shot {name}: {len(data)} bytes", flush=True)
    if len(data) < 10000:
        raise RuntimeError(f"screenshot {name} too small: {len(data)}")


def swipe_capture(prefix):
    proc = subprocess.Popen(
        ["adb", "shell", "input", "swipe", "900", "1350", "300", "1350", "6000"]
    )
    time.sleep(2.5)
    shot(f"{prefix}-mid-swipe.png")
    proc.wait(timeout=30)
    time.sleep(2)
    shot(f"{prefix}-after-swipe.png")
    root = dump(f"{prefix}-after-swipe.xml")
    print(prefix, "after texts:", texts(root)[:40], flush=True)
    adb("shell", "input", "swipe", "300", "1350", "900", "1350", "500")
    time.sleep(2)


def capture_mode(prefix):
    time.sleep(2)
    shot(f"{prefix}-rest.png")
    root = dump(f"{prefix}-rest.xml")
    print(prefix, "rest texts:", texts(root)[:40], flush=True)
    swipe_capture(prefix)


def main():
    deadline = time.time() + 90
    opened = False
    while time.time() < deadline:
        root = dump("home-window.xml")
        print("home texts:", texts(root)[:40], flush=True)
        if find(root, contains="View:") is not None:
            opened = True
            break
        deny = find(root, text="Don't allow")
        if deny is not None:
            tap(deny, "Don't allow")
            time.sleep(2)
            continue
        sample = find(root, contains="Explore an optional sample trip")
        if sample is not None:
            shot("home.png")
            tap(sample, "Explore an optional sample trip")
            opened = True
            break
        time.sleep(3)
    if not opened:
        shot("home.png")
        raise RuntimeError("sample trip entry never appeared on home")
    deadline = time.time() + 60
    while time.time() < deadline:
        root = dump("calendar-window.xml")
        print("calendar texts:", texts(root)[:40], flush=True)
        if find(root, contains="View:") is not None:
            break
        time.sleep(3)
    else:
        shot("calendar-not-open.png")
        raise RuntimeError("calendar View control never appeared")
    capture_mode("calendar-default")
    shutil.copyfile("calendar-default-rest.png", "calendar-screenshot.png")
    shutil.copyfile("calendar-default-mid-swipe.png", "calendar-swipe-screenshot.png")
    shutil.copyfile("calendar-default-after-swipe.png", "calendar-after-swipe-screenshot.png")
    for surface, label in MODES:
        root = dump(f"calendar-{surface}-before-menu.xml")
        button = find(root, rid="calendar-view-mode")
        if button is None:
            button = find(root, contains="View:")
        if button is None:
            raise RuntimeError(f"view-mode button not found before {surface}")
        tap(button, "view-mode button")
        deadline = time.time() + 30
        item = None
        while time.time() < deadline:
            root = dump(f"calendar-{surface}-menu.xml")
            print(surface, "menu texts:", texts(root)[:40], flush=True)
            item = find(root, rid=f"calendar-view-{surface}")
            if item is None:
                item = find(root, text=label)
            if item is not None:
                break
            time.sleep(2)
        if item is None:
            shot(f"calendar-{surface}-menu-missing.png")
            raise RuntimeError(f"menu item {surface}/{label} not found")
        tap(item, f"{surface} ({label})")
        capture_mode(f"calendar-{surface}")
    print("all calendar modes captured", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
