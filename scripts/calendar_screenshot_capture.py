"""Capture calendar rest / mid-swipe / after-swipe screenshots on an emulator.

Navigation is by visible text / Compose test-tag resource-id from the
uiautomator hierarchy. The only fixed coordinates are the pager drag,
whose height is chosen per mode. The drag is explicit motionevent
DOWN/MOVE/UP steps, so mid-swipe is taken with the finger still down.
The sample trip is exactly 4 days, so the default 4-day window is a
single page with no adjacent page inside the trip: swiping there must
snap back (asserted). The window is then set to 2 days via the
custom-days dialog so every mode has an adjacent page to drag in, and
the grid swipe is asserted to actually page (Day 1-2 -> Day 3-4 ->
back) with a slow, diagonal, dwell-first drag like a real finger.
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
    # uiautomator intermittently fails with "null root node" while the
    # window is still settling; retry instead of failing the proof.
    last = None
    for attempt in range(6):
        adb("shell", "uiautomator", "dump", f"/sdcard/{name}.xml")
        adb("pull", f"/sdcard/{name}.xml", f"{name}.xml")
        try:
            return ET.parse(f"{name}.xml").getroot()
        except Exception as exc:
            last = exc
            time.sleep(1.5)
    raise last

def center(el):
    m = re.findall(r"\d+", el.get("bounds"))
    x1, y1, x2, y2 = map(int, m)
    return (x1 + x2) // 2, (y1 + y2) // 2

def tap_text(root, text, exact=True, desc=False):
    attr = "content-desc" if desc else "text"
    for el in root.iter("node"):
        value = el.get(attr) or ""
        if (value == text) if exact else (text in value):
            x, y = center(el)
            adb("shell", "input", "tap", str(x), str(y))
            time.sleep(1.2)
            return True
    return False

def tap_id(root, suffix):
    for el in root.iter("node"):
        if (el.get("resource-id") or "").endswith(suffix):
            x, y = center(el)
            adb("shell", "input", "tap", str(x), str(y))
            time.sleep(1.2)
            return True
    return False

def shot(name):
    with open(f"{name}.png", "wb") as f:
        f.write(adb("exec-out", "screencap", "-p").stdout)
    print(name, os.path.getsize(f"{name}.png"), "bytes")

def texts(root):
    return [(el.get("text") or "") for el in root.iter("node") if el.get("text")]

def drag_steps(x_from, x_to, y, steps=24, y_to=None, dwell=0.0):
    """Explicit DOWN/MOVE/UP so a screenshot can be taken mid-drag.

    y_to adds vertical drift: a real finger swipe is diagonal, unlike
    `input swipe`, which is perfectly horizontal and crosses the
    horizontal touch slop before nested vertical scrollers or event
    cards can claim the gesture. That gap is how the HorizontalPager
    previews passed on the emulator but ruined swiping on a phone.
    """
    if y_to is None:
        y_to = y
    adb("shell", "input", "motionevent", "DOWN", str(x_from), str(y))
    if dwell:
        time.sleep(dwell)
    for i in range(1, steps + 1):
        x = x_from + (x_to - x_from) * i // steps
        yy = y + (y_to - y) * i // steps
        adb("shell", "input", "motionevent", "MOVE", str(x), str(yy))
        time.sleep(0.05)

def drag_up(x, y):
    adb("shell", "input", "motionevent", "UP", str(x), str(y))
    time.sleep(1.2)

def swipe_capture(prefix, y):
    shot(f"calendar-{prefix}-rest")
    # Swipe to the next page: left in LTR, right in RTL. Slow, diagonal,
    # starting mid-screen on the scrollable/event surface, with a short
    # dwell first -- the shape of a real finger swipe.
    x_from, x_to = (130, 830) if RTL else (830, 180)
    drag_steps(x_from, (x_from + x_to) // 2, y, steps=12, y_to=y + 70, dwell=0.25)
    shot(f"calendar-{prefix}-midswipe")
    drag_steps((x_from + x_to) // 2, x_to, y + 70, steps=12, y_to=y + 140)
    drag_up(x_to, y + 140)
    shot(f"calendar-{prefix}-after")
    root = dump(f"ui-{prefix}-after")
    print(prefix, "after texts:", texts(root)[:40])
    if prefix == "default4":
        # The 4-day sample trip fills the whole default window, so there
        # is no next page inside the trip: the swipe must snap back.
        assert any("Day 1 morning" in t for t in texts(root)), (
            "default 4-day window should snap back after edge swipe")
        assert not any("Day 5" in t for t in texts(root)), (
            "no Day 5 page exists in the 4-day sample trip")
        print("GATE default4 edge snap-back PASS")
    if prefix == "grid":
        # 2-day window: the same drag must page Day 1-2 -> Day 3-4.
        assert any("Day 3 morning" in t for t in texts(root)), (
            "expected Day 3 page after swipe in 2-day grid")
        assert not any("Day 1 morning" in t for t in texts(root)), (
            "Day 1 should be paged away in 2-day grid")
        print("GATE grid swipe pages to Day 3 PASS")
    # Swipe back to rest.
    drag_steps(x_to, x_from, y + 140, steps=16, y_to=y, dwell=0.15)
    drag_up(x_from, y)
    if prefix == "grid":
        root = dump("ui-grid-back")
        assert any("Day 1 morning" in t for t in texts(root)), (
            "expected Day 1 page after swipe back in 2-day grid")
        print("GATE grid swipe back to Day 1 PASS")

def capture_mode(prefix, label, y):
    root = dump(f"ui-{prefix}")
    if not tap_text(root, label):
        root = dump(f"ui-{prefix}-b")
        if not tap_text(root, label):
            print(prefix, "mode chip not found; texts:", texts(root)[:40])
            return
    swipe_capture(prefix, y)

def set_two_day_window():
    root = dump("ui-window")
    if not tap_id(root, "calendar-window-menu"):
        print("window menu not found; texts:", texts(root)[:40])
        return
    root = dump("ui-window-menu")
    if not tap_text(root, "Custom", exact=False):
        print("Custom days not found; texts:", texts(root)[:40])
        return
    root = dump("ui-custom-days")
    # The dialog has a numeric field; replace its value with 2.
    for el in root.iter("node"):
        if "EditText" in (el.get("class") or ""):
            x, y = center(el)
            adb("shell", "input", "tap", str(x), str(y))
            time.sleep(0.6)
            adb("shell", "input", "keyevent", "KEYCODE_MOVE_END")
            for _ in range(4):
                adb("shell", "input", "keyevent", "KEYCODE_DEL")
            adb("shell", "input", "text", "2")
            time.sleep(0.6)
            break
    root = dump("ui-custom-days-filled")
    if not (tap_text(root, "Apply") or tap_text(root, "OK") or tap_text(root, "Save")):
        print("Apply not found; texts:", texts(root)[:40])
        return
    time.sleep(1.5)

def gate_checks():
    """Human-gesture gates the old screenshot-only proof never asserted.

    A partial drag must settle back, a vertical drag must still scroll
    the grid, and a tap on an event must still open its detail. These
    are the gestures a pager/scroller ownership change breaks first.
    """
    # Partial drag (80px, under the 48dp finish threshold): settle back.
    drag_steps(880, 800, 1000, steps=10, y_to=1030, dwell=0.2)
    drag_up(800, 1030)
    root = dump("ui-gate-partial")
    assert any("Day 1 morning" in t for t in texts(root)), "partial drag should settle back"
    print("GATE partial-drag settle-back PASS")
    # Vertical drag: grid scrolls, page does not change.
    before = open("calendar-default4-rest.png", "rb").read() if os.path.exists("calendar-default4-rest.png") else b""
    adb("shell", "input", "swipe", "540", "1500", "540", "700", "600")
    time.sleep(1.2)
    shot("calendar-gate-vertical")
    after = open("calendar-gate-vertical.png", "rb").read()
    root = dump("ui-gate-vertical")
    assert any("Day 1 morning" in t or "Day 2 morning" in t for t in texts(root)), (
        "vertical scroll should not change the page")
    assert after != before, "vertical drag should scroll the grid"
    print("GATE vertical scroll PASS")
    # Scroll back up, then tap an event: detail must open.
    adb("shell", "input", "swipe", "540", "700", "540", "1500", "600")
    time.sleep(1.2)
    root = dump("ui-gate-tap")
    tapped = tap_text(root, "Day 1 morning")
    if tapped:
        root = dump("ui-gate-detail")
        print("detail texts:", texts(root)[:40])
        assert any("Day 1 morning" in t for t in texts(root)), "event detail should open on tap"
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(1.2)
        print("GATE tap opens event PASS")
    else:
        print("GATE tap skipped: event text not found")

def main():
    adb("shell", "am", "force-stop", "com.vuelty.travel")
    time.sleep(1)
    adb("shell", "monkey", "-p", "com.vuelty.travel", "-c", "android.intent.category.LAUNCHER", "1")
    time.sleep(4)
    root = dump("ui-home")
    print("home texts:", texts(root)[:40])
    if not tap_id(root, "trip-card-sample"):
        tap_text(root, "Sample", exact=False)
    time.sleep(2)
    root = dump("ui-trip")
    print("trip texts:", texts(root)[:40])
    if not tap_id(root, "tab-calendar"):
        tap_text(root, "Calendar")
    time.sleep(2)
    root = dump("ui-calendar")
    print("calendar texts:", texts(root)[:40])
    # Default 4-day window first, as opened (single page, edge snap-back).
    swipe_capture("default4", 1000)
    gate_checks()  # after the swipe-away-and-back, grid is at rest again
    # Then a 2-day window so every mode has an adjacent page to drag in.
    set_two_day_window()
    root = dump("ui-calendar-2day")
    print("2-day calendar texts:", texts(root)[:40])
    for prefix, label, y in MODES:
        capture_mode(prefix, label, y)
    print("done")

if __name__ == "__main__":
    main()
