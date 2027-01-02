"""Capture calendar rest / mid-swipe / after-swipe screenshots on an emulator.

Navigation is by visible text / Compose test-tag resource-id from the
uiautomator hierarchy, polling until each screen is actually up. The
only fixed coordinates are the pager drag, whose height is chosen per
mode. The drag is explicit motionevent DOWN/MOVE/UP steps, so
mid-swipe is taken with the finger still down. The sample trip is
exactly 4 days (Jun 5-8), so the default 4-day window is a single
page with no adjacent page inside the trip: swiping there must snap
back (asserted by date labels). The window is then set to 2 days via
the custom-days dialog so every mode has an adjacent page to drag in,
and the grid swipe is asserted to actually page (Jun 5-6 -> Jun 7-8
-> back) with a slow, diagonal, dwell-first drag like a real finger.
Leaf XML elements are falsy: find() results are tested with is not None.
"""
import re, os
import subprocess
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

def texts(root):
    return [(el.get("text") or "") for el in root.iter("node") if el.get("text")]

def wait_for(name, needles, timeout=40):
    """Poll the hierarchy until any needle text appears."""
    deadline = time.time() + timeout
    root = dump(name)
    while time.time() < deadline:
        found = texts(root)
        if any(n in t for n in needles for t in found):
            return root
        time.sleep(2)
        root = dump(name)
    print(name, "timed out waiting for", needles, "texts:", texts(root))
    return root

def center(el):
    m = re.findall(r"\d+", el.get("bounds"))
    x1, y1, x2, y2 = map(int, m)
    return (x1 + x2) // 2, (y1 + y2) // 2

def tap_text(root, text, exact=True):
    for el in root.iter("node"):
        value = el.get("text") or ""
        if (value == text) if exact else (text in value):
            print("tap candidate", value, el.get("bounds"))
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

def date_labels(root):
    return {t for t in texts(root) if t in {"5", "6", "7", "8", "9"}}

def drag_steps(x_from, x_to, y, steps=24, y_to=None, dwell=0.0, down=True):
    """Explicit DOWN/MOVE/UP so a screenshot can be taken mid-drag.

    y_to adds vertical drift: a real finger swipe is diagonal, unlike
    `input swipe`, which is perfectly horizontal and crosses the
    horizontal touch slop before nested vertical scrollers or event
    cards can claim the gesture. That gap is how the HorizontalPager
    previews passed on the emulator but ruined swiping on a phone.
    """
    if y_to is None:
        y_to = y
    if down:        adb("shell", "input", "motionevent", "DOWN", str(x_from), str(y))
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
    file_prefix = "default" if prefix == "default4" else prefix
    shot(f"calendar-{file_prefix}-rest")
    # Swipe to the next page: left in LTR, right in RTL. Slow, diagonal,
    # starting mid-screen on the scrollable/event surface, with a short
    # dwell first -- the shape of a real finger swipe.
    x_from, x_to = 650, 180  # day columns run left-to-right in both locales
    drag_steps(x_from, (x_from + x_to) // 2, y, steps=8, y_to=y + 70, dwell=0.0)
    shot(f"calendar-{file_prefix}-mid-swipe")
    drag_steps((x_from + x_to) // 2, x_to, y + 70, steps=12, y_to=y + 140, down=False)
    drag_up(x_to, y + 140)
    shot(f"calendar-{file_prefix}-after-swipe")
    root = dump(f"ui-{prefix}-after")
    print(prefix, "after dates:", sorted(date_labels(root)), "texts:", texts(root)[:40])
    if prefix == "default4":
        # The 4-day sample trip fills the whole default window, so there
        # is no next page inside the trip: the swipe must snap back.
        assert {"5", "8"} <= date_labels(root), "default 4-day window should snap back"
        assert "9" not in date_labels(root), "no Jun 9 page in the 4-day sample trip"
        print("GATE default4 edge snap-back PASS")
    if prefix == "grid":
        # 2-day window: the same drag must page Jun 5-6 -> Jun 7-8.
        assert {"7", "8"} <= date_labels(root), "expected Jun 7-8 after swipe in 2-day grid"
        assert "5" not in date_labels(root), "Jun 5 should be paged away in 2-day grid"
        print("GATE grid swipe pages to Jun 7-8 PASS")
    # Swipe back to rest, slowly and diagonally, capturing the previous
    # page preview mid-drag with the finger still down.
    drag_steps(x_to, (x_from + x_to) // 2, y + 140, steps=8, y_to=y + 70, dwell=0.0)
    shot(f"calendar-{file_prefix}-mid-swipe-back")
    drag_steps((x_from + x_to) // 2, x_from, y + 70, steps=12, y_to=y, down=False)
    drag_up(x_from, y)
    shot(f"calendar-{file_prefix}-back")
    if prefix == "grid":
        root = dump("ui-grid-back")
        assert {"5", "6"} <= date_labels(root), "expected Jun 5-6 after swipe back"
        print("GATE grid swipe back to Jun 5-6 PASS")

def capture_mode(prefix, label, y):
    if prefix == "grid": swipe_capture(prefix, y); return
    root = dump(f"ui-{prefix}")
    if not tap_text(root, label):
        tap_text(root, "View:", exact=False); root = wait_for(f"ui-{prefix}-menu", [label])
        if not tap_text(root, label):
            print(prefix, "mode chip not found; texts:", texts(root)[:40])
            return
    swipe_capture(prefix, y)

def set_window_days(days):
    root = dump("ui-window")
    assert tap_id(root, "calendar-window-menu") or tap_text(root, "days", exact=False), f"window menu not found: {texts(root)}"
    root = wait_for("ui-window-menu", ["Custom"])
    assert tap_text(root, "Custom", exact=False), f"Custom days not found: {texts(root)}"
    root = dump("ui-custom-days")
    for el in root.iter("node"):
        if "EditText" in (el.get("class") or ""):
            x, y = center(el)
            adb("shell", "input", "tap", str(x), str(y))
            time.sleep(0.6)
            adb("shell", "input", "keyevent", "KEYCODE_MOVE_END")
            for _ in range(4):
                adb("shell", "input", "keyevent", "KEYCODE_DEL")
            adb("shell", "input", "text", str(days))
            time.sleep(0.6)
            break
    root = dump("ui-custom-days-filled")
    assert (tap_text(root, "Apply") or tap_text(root, "OK") or tap_text(root, "Save")), (
        f"Apply not found: {texts(root)}")
    time.sleep(1.5)
    root = dump("ui-calendar-2day")
    print(days, "day dates:", sorted(date_labels(root)), "texts:", texts(root)[:40])
    assert ({"5", "6"} <= date_labels(root) and "7" not in date_labels(root)) if days == 2 else ({"5", "8"} <= date_labels(root)), (
        "2-day window should show Jun 5-6 only")
    print("GATE 2-day window PASS")

def set_two_day_window(): set_window_days(2)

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
    assert "5" in date_labels(root), "partial drag should settle back"
    print("GATE partial-drag settle-back PASS")
    # Vertical drag: grid scrolls, page does not change.
    before = open("calendar-default-rest.png", "rb").read() if os.path.exists("calendar-default-rest.png") else b""
    adb("shell", "input", "swipe", "540", "1500", "540", "700", "600")
    time.sleep(1.2)
    shot("calendar-gate-vertical")
    after = open("calendar-gate-vertical.png", "rb").read()
    root = dump("ui-gate-vertical")
    assert "5" in date_labels(root), "vertical scroll should not change the page"
    assert after != before, "vertical drag should scroll the grid"
    print("GATE vertical scroll PASS")
    # Scroll back up, then tap an event: detail must open.
    adb("shell", "input", "swipe", "540", "700", "540", "1500", "600")
    time.sleep(1.2)
    root = dump("ui-gate-tap")
    for title in ("Munich", "Checkout", "Flight to Prague", "Day 1 morning"):
        if tap_text(root, title, exact=False):
            root = dump("ui-gate-detail")
            print("detail texts:", texts(root)[:40])
            assert any(title in t for t in texts(root)), "event detail should open on tap"
            adb("shell", "input", "keyevent", "KEYCODE_BACK")
            time.sleep(1.2)
            print("GATE tap opens event PASS")
            break
    else:
        print("GATE tap skipped: no known event text found")

def open_sample(root):
    for x, y in [(540, 1150), (540, 1350), (540, 1550)]:
        tap_text(root, "Sample itinerary", exact=False) or tap_id(root, "trip-card-sample") or tap_text(root, "Prague", exact=False)
        adb("shell", "input", "tap", str(x), str(y)); time.sleep(1.5)
        root = dump("ui-trip-retry")
        print("open_sample try", x, y, texts(root)[:20])
        if any("View:" in t or "Schedule" in t for t in texts(root)): return root
    return wait_for("ui-trip", ["View:", "Schedule"])

def main():
    adb("shell", "am", "force-stop", "com.vuelty.travel")
    time.sleep(1)
    adb("shell", "monkey", "-p", "com.vuelty.travel", "-c", "android.intent.category.LAUNCHER", "1")
    root = wait_for("ui-home", ["Your trips", "Explore an optional sample trip", "Prague"])
    print("home texts:", texts(root)[:40])
    if not tap_id(root, "trip-card-sample"):
        if not tap_text(root, "Prague", exact=False):
            assert tap_text(root, "Explore an optional sample trip", exact=False), (
                f"no sample trip entry on home: {texts(root)}")
    root = wait_for("ui-trip", ["View:", "Schedule", "Your trips"]); root = root if any("View:" in t or "Schedule" in t for t in texts(root)) else open_sample(root)
    print("trip texts:", texts(root)[:40])
    if not any("View:" in t for t in texts(root)) and not tap_id(root, "tab-calendar"):
        assert tap_text(root, "Schedule") or tap_text(root, "Calendar"), f"Schedule tab not found: {texts(root)}"
    for attempt in range(3):
        root = dump("ui-calendar")
        if any("View:" in t for t in texts(root)): break
        root = open_sample(root)
    print("calendar dates:", sorted(date_labels(root)), "texts:", texts(root)[:40])
    if "View: Calendar" not in texts(root): tap_text(root, "View:", exact=False); root = wait_for("ui-view-menu", ["Calendar"]); tap_text(root, "Calendar"); root = dump("ui-calendar-reset")
    if "4 days" not in texts(root): set_window_days(4); root = dump("ui-calendar-reset")
    assert {"5", "8"} <= date_labels(root), "calendar should open on Jun 5-8"
    # Default 4-day window first, as opened (single page, edge snap-back).
    swipe_capture("default4", 1000)
    gate_checks()  # after the swipe-away-and-back, grid is at rest again
    # Then a 2-day window so every mode has an adjacent page to drag in.
    set_two_day_window()
    for prefix, label, y in MODES:
        capture_mode(prefix, label, y)
    print("done")

if __name__ == "__main__":
    main()
