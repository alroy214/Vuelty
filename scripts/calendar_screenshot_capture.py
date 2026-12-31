"""Capture calendar rest / mid-swipe / after-swipe screenshots on an emulator.

Navigation is by visible text / Compose test-tag resource-id from the
uiautomator hierarchy. The only fixed coordinates are the pager drag,
whose height is chosen per mode. The drag is explicit motionevent
DOWN/MOVE/UP steps, so mid-swipe is taken with the finger still down.
The sample trip is exactly 4 days, so the default 4-day window is a
single pager page. It is captured at rest as opened
(calendar-default4-rest.png), then the window is set to 2 days via the
custom-days dialog so every mode, including the default surface, has an
adjacent page to drag in.
Leaf XML elements are falsy: find() results are tested with is not None.
"""
import re, os
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

MODES = [
    ("grid", "Calendar", 1000),
    ("agenda", "Agenda", 1000),
    ("compact", "Compact", 700),
    ("long", "Multi-month", 700),
    ("day", "Day details", 1000),
    ("month", "Month", 700),
]


RTL = os.environ.get("CAL_RTL") == "1"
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


def motion(action, x, y):
    adb("shell", "input", "motionevent", action, str(x), str(y))


def drag_steps(x_from, x_to, y, steps, pause):
    for i in range(1, steps + 1):
        x = int(x_from + (x_to - x_from) * i / steps)
        motion("MOVE", x, y)
        time.sleep(pause)


def swipe_capture(prefix, y):
    motion("DOWN", 130 if RTL else 950, y)
    time.sleep(0.3)
    drag_steps(130 if RTL else 950, 480 if RTL else 600, y, steps=14, pause=0.08)
    shot(f"{prefix}-mid-swipe.png")
    drag_steps(480 if RTL else 600, 830 if RTL else 250, y, steps=14, pause=0.08)
    motion("UP", 830 if RTL else 250, y)
    time.sleep(2)
    shot(f"{prefix}-after-swipe.png")
    root = dump(f"{prefix}-after-swipe.xml")
    print(prefix, "after texts:", texts(root)[:40], flush=True)
    if prefix == "calendar-default":
        after = texts(root)
        assert any("Day 5 morning" in t for t in after), "expected Day 5 page after swipe"
        assert not any("Day 1 morning" in t for t in after), "Day 1 still visible after swipe"
        print("GATE state-after-swipe PASS", flush=True)
    motion("DOWN", 830 if RTL else 250, y)
    time.sleep(0.2)
    drag_steps(830 if RTL else 250, 130 if RTL else 950, y, steps=10, pause=0.04)
    motion("UP", 130 if RTL else 950, y)
    time.sleep(2)


def capture_mode(prefix, y):
    time.sleep(2)
    shot(f"{prefix}-rest.png")
    root = dump(f"{prefix}-rest.xml")
    print(prefix, "rest texts:", texts(root)[:40], flush=True)
    swipe_capture(prefix, y)


def set_two_day_window():
    root = dump("calendar-days-before-menu.xml")
    button = find(root, contains="4 days")
    if button is None:
        raise RuntimeError("4 days window button not found")
    tap(button, "4 days window button")
    deadline = time.time() + 30
    field = None
    while time.time() < deadline:
        root = dump("calendar-days-menu.xml")
        print("days dialog texts:", texts(root)[:40], flush=True)
        field = find(root, text="4")
        if field is not None and find(root, text="Apply") is not None:
            break
        time.sleep(2)
    if field is None:
        shot("calendar-days-menu-missing.png")
        raise RuntimeError("custom days field not found")
    tap(field, "custom days field")
    time.sleep(1)
    adb("shell", "input", "keycombination", "113", "29")
    adb("shell", "input", "text", "2")
    time.sleep(1)
    root = dump("calendar-days-menu.xml")
    print("days dialog after typing:", texts(root)[:40], flush=True)
    apply_button = find(root, text="Apply")
    if apply_button is None:
        shot("calendar-days-menu-missing.png")
        raise RuntimeError("Apply button not found")
    tap(apply_button, "Apply")
    time.sleep(2)


def gate_checks():
    root = dump("gate-before.xml")
    assert any("Day 1 morning" in t for t in texts(root)), "gate: expected Day 1 page"
    y = 700
    motion("DOWN", 200 if RTL else 880, y)
    drag_steps(200 if RTL else 880, 320 if RTL else 760, y, steps=8, pause=0.08)
    shot("gate-partial-mid.png")
    motion("UP", 320 if RTL else 760, y)
    time.sleep(2)
    shot("gate-partial-after.png")
    root = dump("gate-partial-after.xml")
    assert any("Day 1 morning" in t for t in texts(root)), "gate: partial drag changed page"
    print("GATE partial-drag-settles-back PASS", flush=True)
    adb("shell", "input", "swipe", "540", "1500", "540", "800", "600")
    time.sleep(1)
    shot("gate-vertical-scroll.png")
    root = dump("gate-vertical.xml")
    assert any("Day 1" in t for t in texts(root)), "gate: vertical scroll lost page"
    print("GATE vertical-scroll PASS", flush=True)
    adb("shell", "input", "swipe", "540", "800", "540", "1500", "600")
    time.sleep(1)
    adb("shell", "input", "tap", "380" if RTL else "700", "430")
    time.sleep(1)
    shot("gate-day-tap.png")
    root = dump("gate-day-tap.xml")
    assert any("Day 1" in t for t in texts(root)), "gate: day tap lost page"
    print("GATE day-tap PASS", flush=True)


def main():
    deadline = time.time() + 90
    opened = False
    while time.time() < deadline:
        root = dump("home-window.xml")
        print("home texts:", texts(root)[:40], flush=True)
        if find(root, contains="View:") is not None or find(root, contains="תצוגה") is not None:
            opened = True
            break
        deny = find(root, text="Don't allow")
        if deny is not None:
            tap(deny, "Don't allow")
            time.sleep(2)
            continue
        sample = find(root, contains="Explore an optional sample trip"); sample = sample if sample is not None else find(root, contains="צפייה בטיול לדוגמה")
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
        if find(root, contains="View:") is not None or find(root, contains="תצוגה") is not None:
            break
        time.sleep(3)
    else:
        shot("calendar-not-open.png")
        raise RuntimeError("calendar View control never appeared")
    time.sleep(2)
    shot("calendar-default4-rest.png")
    # Default configuration: keep the app's default 4-day window (no forcing).
    capture_mode("calendar-default", 700); gate_checks()
    shutil.copyfile("calendar-default-rest.png", "calendar-screenshot.png")
    shutil.copyfile("calendar-default-mid-swipe.png", "calendar-swipe-screenshot.png")
    shutil.copyfile("calendar-default-after-swipe.png", "calendar-after-swipe-screenshot.png")
    for surface, label, y in MODES:
        root = dump(f"calendar-{surface}-before-menu.xml")
        button = find(root, rid="calendar-view-mode")
        if button is None:
            button = find(root, contains=("תצוגה" if RTL else "View:"))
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
        capture_mode(f"calendar-{surface}", y)
    print("all calendar modes captured", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
