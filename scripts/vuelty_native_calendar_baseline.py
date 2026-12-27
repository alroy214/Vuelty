#!/usr/bin/env python3
"""Signed Normal1222 baseline or exact Normal1223 regression. Disposable emulator only."""
import argparse
from collections import defaultdict
from datetime import date, timedelta
import json
import os
import pathlib
import re
import subprocess
import xml.etree.ElementTree as ET
import vuelty_signed_server_upgrade_ui as ui

ISO = re.compile(r'\d{4}-\d{2}-\d{2}$')
SLOT = re.compile(r'Add event at (\d{4}-\d{2}-\d{2}) (\d{2}:\d{2})
BOUNDS = re.compile(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]$')
PIN = 'f50eafe034470b1054b54ad725d36de53bebb6675b92486f176174f9103b7536'
PIN_1223 = 'b8defc8dc8c0e34c31154b3c5fa03de23fe290719de50492022eb7bf8ca3c0da'

class Blocked(AssertionError):
    pass

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--profile', required=True, choices=['phone', 'tablet'])
    parser.add_argument('--apk', required=True, type=pathlib.Path)
    parser.add_argument('--out', required=True, type=pathlib.Path)
    parser.add_argument('--exact-normal1223', action='store_true')
    args = parser.parse_args()
    expected_pin = PIN_1223 if args.exact_normal1223 else PIN
    args.out.mkdir(parents=True, exist_ok=True)
    width, height, density = ui.display_profile(args.profile)
    results, fixture = [], {}

    def nodes(root):
        return (n for n in root.iter('node') if n.get('package') == ui.PACKAGE)

    def box(node):
        match = BOUNDS.fullmatch(node.get('bounds', ''))
        if not match:
            raise Blocked('native node lacks bounds')
        x, y, X, Y = map(int, match.groups())
        if X <= x or Y <= y:
            raise Blocked('native node empty bounds')
        return x, y, X, Y

    def find(root, label):
        return ui.find(root, label)

    def tap(label):
        ui.tap(ui.visible(label))

    def capture(label):
        root = ui.snapshot()
        ET.ElementTree(root).write(args.out / f'{label}.xml', encoding='utf-8', xml_declaration=True)
        png = subprocess.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True,
                             check=True, timeout=15).stdout
        if not png.startswith(b'\x89PNG\r\n\x1a\n'):
            raise Blocked('native screenshot unavailable')
        (args.out / f'{label}.png').write_bytes(png)
        return root

    def fields(root):
        return sorted((n for n in nodes(root) if n.get('class') == 'android.widget.EditText'
                       and ISO.fullmatch(n.get('text', ''))), key=lambda x: box(x)[1])

    def open_editor(_width, _height):
        tap('Create a trip')
        ui.visible('Plan your trip')
        root = capture('new-trip')
        fs = fields(root)
        # Exact pinned source has two ISO EditTexts in a vertical Column: Start then End.
        # Accessibility sometimes merges the field label into its value. Require
        # exactly two dates with strict vertical order and a system-day start;
        # retain XML and screenshots showing the actual field positions.
        if len(fs) != 2 or box(fs[0])[1] >= box(fs[1])[1]:
            raise Blocked('trip dates cannot be unambiguously identified')
        start, old_end = [n.get('text') for n in fs]
        if start != ui.shell('date', '+%Y-%m-%d').strip():
            raise Blocked('trip default start differs from emulator day')
        d = date.fromisoformat(start)
        if date.fromisoformat(old_end) < d:
            raise Blocked('prefilled date order invalid')
        target = (d + timedelta(days=20)).isoformat()
        ui.tap(fs[1])
        ui.key('KEYCODE_MOVE_END')
        ui.shell('input', 'keyevent', *(['KEYCODE_DEL'] * len(old_end)))
        ui.shell('input', 'text', target)
        ui.hide_keyboard()

        def verified(r):
            values = fields(r)
            return r if len(values) == 2 and [n.get('text') for n in values] == [start, target] else None

        ui.wait('21-day trip fields unchanged/edited', verified, timeout=15)
        capture('trip-dates')
        fixture['start'] = d
        fixture['end'] = date.fromisoformat(target)

    def slots(root):
        groups = defaultdict(dict)
        for n in nodes(root):
            if args.exact_normal1223:
                m = SLOT_1223.fullmatch(n.get('resource-id', ''))
                if m and (n.get('clickable') != 'true' or n.get('enabled') != 'true'):
                    continue
                if m:
                    d = date.fromisoformat(m[1])
                    label = f"Add event on {d.strftime('%A, %B')} {d.day}, {d.year} at {m[2]}"
                    if n.get('content-desc') != label:
                        raise Blocked('candidate slot tag and accessible date disagree')
            else:
                m = SLOT.fullmatch(n.get('content-desc', ''))
            if m:
                try:
                    bounds = box(n)
                except Blocked:
                    continue
                day = date.fromisoformat(m[1])
                existing = groups[m[2]].get(day)
                if existing is not None and existing != bounds:
                    raise Blocked('duplicate date/time nodes with different native bounds')
                groups[m[2]][day] = bounds
        return groups

    def seven(root):
        matches = [tuple(sorted(ds)) for ds in slots(root).values() if len(ds) == 7]
        if not matches:
            return None
        days = matches[0]
        if any(v != days for v in matches) or any(b-a != timedelta(days=1) for a, b in zip(days, days[1:])):
            raise Blocked('ambiguous native grid dates')
        return days

    def grid_box(root):
        candidates = []
        for ds in slots(root).values():
            if len(ds) != 7:
                continue
            b = [ds[d] for d in sorted(ds)]
            y, Y = max(z[1] for z in b), min(z[3] for z in b)
            if Y-y >= 10 and b[-1][2]-b[0][0] >= 90:
                candidates.append((b[0][0], y, b[-1][2], Y))
        if not candidates:
            raise Blocked('no same-hour native grid swipe region')
        return candidates[len(candidates)//2]

    def nav_box(root):
        prev, nxt = find(root, 'Previous dates'), find(root, 'Next dates')
        if prev is None or nxt is None:
            raise Blocked('date navigation anchors absent')
        p, n = box(prev), box(nxt)
        x, y, X, Y = p[2], max(p[1], n[1]), n[0], min(p[3], n[3])
        if X-x < 90 or Y <= y:
            raise Blocked('native title row too small')
        return x, y, X, Y

    def rail_box(root):
        if args.exact_normal1223:
            rail = [n for n in nodes(root) if n.get('resource-id') == 'calendar-grid-stays']
        else:
            rail = [n for n in nodes(root) if n.get('content-desc') == 'Stays' and not n.get('text')]
        if len(rail) != 1:
            raise Blocked('Stays rail not unambiguous')
        x, _, X, _ = grid_box(root)
        _, y, _, Y = box(rail[0])
        return x, y, X, Y

    def drag(bounds, forward, duration):
        x, y, X, Y = bounds
        if not (0 <= x < X <= width and 0 <= y < Y <= height) or X-x < 90 or Y-y < 10:
            raise Blocked('native swipe surface too small')
        lo, hi, mid = x+(X-x)//8, X-(X-x)//8, (y+Y)//2
        a, b = (hi, lo) if forward else (lo, hi)
        ui.shell('input', 'swipe', str(a), str(mid), str(b), str(mid), str(duration))

    def shift(days, count):
        return tuple(d+timedelta(days=count) for d in days)

    def expect(reader, expected, label):
        return ui.wait(label, lambda r: expected if reader(r) == expected else None, timeout=12)

    def gesture(name, surface, reader, before, after, forward, duration):
        root = capture(name+'-before')
        try:
            if reader(root) != before:
                raise Blocked('not at exact expected starting date')
            drag(surface(root), forward, duration)
            expect(reader, after, name)
            results.append({'case': name, 'status': 'PASS', 'expected': [str(x) for x in after]})
        except Blocked as exc:
            results.append({'case': name, 'status': 'BLOCKED', 'reason': str(exc)})
        except Exception as exc:
            results.append({'case': name, 'status': 'FAIL', 'reason': str(exc)})
        finally:
            capture(name+'-after')

    def reset_grid(expected):
        for _ in range(3):
            now = seven(ui.snapshot())
            if now == expected:
                return
            if now is None or (expected[0]-now[0]).days % 7:
                raise Blocked('grid date reset cannot be proven')
            direction = 7 if now[0] < expected[0] else -7
            tap('Next dates' if direction > 0 else 'Previous dates')
            expect(seven, shift(now, direction), 'explicit reset after previous gesture')
        raise Blocked('grid reset exhausted')

    def day_date(root):
        # Date title must be inside the actual native navigation row, not any
        # unrelated event or day label elsewhere on screen.
        x, y, X, Y = nav_box(root)
        possible = []
        for n in nodes(root):
            try:
                nx, ny, NX, NY = box(n)
            except Blocked:
                continue
            if nx < x or NX > X or ny < y or NY > Y:
                continue
            s = n.get('text', '').strip()
            for offset in range(21):
                d = fixture['start'] + timedelta(days=offset)
                if s == f'{d.strftime("%b")} {d.day}':
                    possible.append(d)
        found = set(possible)
        return tuple(found) if len(found) == 1 else None

    def day_box(root):
        _, _, _, bottom = nav_box(root)
        candidates = []
        for n in nodes(root):
            if args.exact_normal1223:
                if n.get('resource-id') != 'calendar-day-body':
                    continue
            elif n.get('scrollable') != 'true':
                continue
            try:
                x, y, X, Y = box(n)
            except Blocked:
                continue
            if y >= bottom and X-x > width//2 and Y-y > height//5:
                candidates.append((x,y,X,Y))
        if len(candidates) != 1:
            raise Blocked('Day detail scroll surface not uniquely bounded')
        return candidates[0]

    safe_emulator = False
    try:
        if os.environ.get('GITHUB_ACTIONS') != 'true':
            raise Blocked('native baseline is restricted to disposable CI')
        devices = [line.split() for line in ui.adb('devices').splitlines()[1:] if line.strip()]
        if len(devices) != 1 or len(devices[0]) != 2 or not devices[0][0].startswith('emulator-') or devices[0][1] != 'device':
            raise Blocked('exactly one connected disposable emulator required')
        if ui.shell('getprop', 'ro.kernel.qemu').strip() != '1':
            raise Blocked('not an Android emulator')
        if f'package:{ui.PACKAGE}' in ui.shell('pm','list','packages',ui.PACKAGE).splitlines():
            raise Blocked('baseline package was already installed')
        safe_emulator = True
        if args.exact_normal1223 and args.apk.stat().st_size != 8552399:
            raise Blocked('signed candidate size differs')
        if ui.digest(args.apk) != expected_pin:
            raise Blocked('signed audit digest differs')
        ui.shell('wm', 'size', f'{width}x{height}')
        ui.shell('wm', 'density', str(density))
        ui.assert_effective_display('size', f'{width}x{height}')
        ui.assert_effective_display('density', str(density))
        ui.adb('install', str(args.apk))
        ui.assert_installed_bytes(expected_pin)
        ui.launch()
        initial = capture('first-launch')
        if args.exact_normal1223 and not any(nodes(initial)):
            system = [n for n in initial.iter('node') if n.get('package') == 'android']
            title = [n for n in system if n.get('resource-id') == 'android:id/alertTitle'
                     and n.get('text') == "Pixel Launcher isn't responding"]
            close = [n for n in system if n.get('resource-id') == 'android:id/aerr_close'
                     and n.get('text') == 'Close app']
            wait = [n for n in system if n.get('resource-id') == 'android:id/aerr_wait'
                    and n.get('text') == 'Wait']
            if len(title) != 1 or len(close) != 1 or len(wait) != 1:
                raise Blocked('candidate launch obstructed by unknown non-app surface')
            ui.tap(close[0])
            ui.launch()
            ui.wait('candidate app after one launcher-overlay recovery',
                    lambda r: r if any(nodes(r)) else None, timeout=20)
            capture('first-launch-after-launcher-recovery')
        fixture_date = ui.make_fixture(width, height, open_editor=open_editor)
        if fixture_date != fixture['start'].isoformat():
            raise Blocked('fixture event date differs from trip start')
        ui.tap(ui.visible(ui.TRIP))
        tap('Date range')
        tap('7 days')
        first = ui.wait('seven initially visible native dates', seven, timeout=20)
        if first[0] != fixture['start']:
            raise Blocked('unexpected fixture grid start')
        anchor = shift(first, 7)
        tap('Next dates')
        expect(seven, anchor, 'interior grid page')
        for name, surface in [('grid', grid_box), ('header', nav_box), ('stays', rail_box)]:
            for duration in (220, 500):
                reset_grid(anchor)
                gesture(f'{name}-{duration}-forward', surface, seven, anchor, shift(anchor,7), True, duration)
                reset_grid(shift(anchor,7))
                gesture(f'{name}-{duration}-reverse', surface, seven, shift(anchor,7), anchor, False, duration)
        reset_grid(anchor)
        tap('View: Calendar')
        tap('Day details')
        day0 = ui.wait('native Day title date', day_date, timeout=12)
        tap('Next dates')
        day1 = (day0[0] + timedelta(days=1),)
        expect(day_date, day1, 'Day explicit next')
        tap('Previous dates')
        expect(day_date, day0, 'Day explicit previous')
        gesture('day-body-forward', day_box, day_date, day0, day1, True, 300)
        now = day_date(ui.snapshot())
        if now == day0:
            tap('Next dates')
            expect(day_date, day1, 'explicit reverse start')
        elif now != day1:
            raise Blocked('Day swipe landed on unknown date')
        gesture('day-body-reverse', day_box, day_date, day1, day0, False, 300)
        ui.reset_activity()
        ui.verify_fixture(fixture_date)
        capture('fixture-retained')
        results.append({'case': 'fixture-retained', 'status': 'PASS'})
    except Blocked as exc:
        results.append({'case': 'journey', 'status': 'BLOCKED', 'reason': str(exc)})
    except Exception as exc:
        results.append({'case': 'journey', 'status': 'FAIL', 'reason': str(exc)})
    finally:
        if safe_emulator:
            try:
                capture('final')
            except Exception:
                pass
        (args.out/'result.json').write_text(json.dumps(results, indent=2), encoding='utf-8')
        print(json.dumps(results, indent=2))
    if not results or any(r['status'] != 'PASS' for r in results):
        raise SystemExit(1)

if __name__ == '__main__':
    main()
)
SLOT_1223 = re.compile(r'calendar-grid-slot-(\d{4}-\d{2}-\d{2})-(\d{2}:\d{2})
BOUNDS = re.compile(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]$')
PIN = 'f50eafe034470b1054b54ad725d36de53bebb6675b92486f176174f9103b7536'
PIN_1223 = 'b8defc8dc8c0e34c31154b3c5fa03de23fe290719de50492022eb7bf8ca3c0da'

class Blocked(AssertionError):
    pass

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--profile', required=True, choices=['phone', 'tablet'])
    parser.add_argument('--apk', required=True, type=pathlib.Path)
    parser.add_argument('--out', required=True, type=pathlib.Path)
    parser.add_argument('--exact-normal1223', action='store_true')
    args = parser.parse_args()
    expected_pin = PIN_1223 if args.exact_normal1223 else PIN
    args.out.mkdir(parents=True, exist_ok=True)
    width, height, density = ui.display_profile(args.profile)
    results, fixture = [], {}

    def nodes(root):
        return (n for n in root.iter('node') if n.get('package') == ui.PACKAGE)

    def box(node):
        match = BOUNDS.fullmatch(node.get('bounds', ''))
        if not match:
            raise Blocked('native node lacks bounds')
        x, y, X, Y = map(int, match.groups())
        if X <= x or Y <= y:
            raise Blocked('native node empty bounds')
        return x, y, X, Y

    def find(root, label):
        return ui.find(root, label)

    def tap(label):
        ui.tap(ui.visible(label))

    def capture(label):
        root = ui.snapshot()
        ET.ElementTree(root).write(args.out / f'{label}.xml', encoding='utf-8', xml_declaration=True)
        png = subprocess.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True,
                             check=True, timeout=15).stdout
        if not png.startswith(b'\x89PNG\r\n\x1a\n'):
            raise Blocked('native screenshot unavailable')
        (args.out / f'{label}.png').write_bytes(png)
        return root

    def fields(root):
        return sorted((n for n in nodes(root) if n.get('class') == 'android.widget.EditText'
                       and ISO.fullmatch(n.get('text', ''))), key=lambda x: box(x)[1])

    def open_editor(_width, _height):
        tap('Create a trip')
        ui.visible('Plan your trip')
        root = capture('new-trip')
        fs = fields(root)
        # Exact pinned source has two ISO EditTexts in a vertical Column: Start then End.
        # Accessibility sometimes merges the field label into its value. Require
        # exactly two dates with strict vertical order and a system-day start;
        # retain XML and screenshots showing the actual field positions.
        if len(fs) != 2 or box(fs[0])[1] >= box(fs[1])[1]:
            raise Blocked('trip dates cannot be unambiguously identified')
        start, old_end = [n.get('text') for n in fs]
        if start != ui.shell('date', '+%Y-%m-%d').strip():
            raise Blocked('trip default start differs from emulator day')
        d = date.fromisoformat(start)
        if date.fromisoformat(old_end) < d:
            raise Blocked('prefilled date order invalid')
        target = (d + timedelta(days=20)).isoformat()
        ui.tap(fs[1])
        ui.key('KEYCODE_MOVE_END')
        ui.shell('input', 'keyevent', *(['KEYCODE_DEL'] * len(old_end)))
        ui.shell('input', 'text', target)
        ui.hide_keyboard()

        def verified(r):
            values = fields(r)
            return r if len(values) == 2 and [n.get('text') for n in values] == [start, target] else None

        ui.wait('21-day trip fields unchanged/edited', verified, timeout=15)
        capture('trip-dates')
        fixture['start'] = d
        fixture['end'] = date.fromisoformat(target)

    def slots(root):
        groups = defaultdict(dict)
        for n in nodes(root):
            m = SLOT.fullmatch(n.get('content-desc', ''))
            if m:
                try:
                    bounds = box(n)
                except Blocked:
                    continue
                day = date.fromisoformat(m[1])
                existing = groups[m[2]].get(day)
                if existing is not None and existing != bounds:
                    raise Blocked('duplicate date/time nodes with different native bounds')
                groups[m[2]][day] = bounds
        return groups

    def seven(root):
        matches = [tuple(sorted(ds)) for ds in slots(root).values() if len(ds) == 7]
        if not matches:
            return None
        days = matches[0]
        if any(v != days for v in matches) or any(b-a != timedelta(days=1) for a, b in zip(days, days[1:])):
            raise Blocked('ambiguous native grid dates')
        return days

    def grid_box(root):
        candidates = []
        for ds in slots(root).values():
            if len(ds) != 7:
                continue
            b = [ds[d] for d in sorted(ds)]
            y, Y = max(z[1] for z in b), min(z[3] for z in b)
            if Y-y >= 10 and b[-1][2]-b[0][0] >= 90:
                candidates.append((b[0][0], y, b[-1][2], Y))
        if not candidates:
            raise Blocked('no same-hour native grid swipe region')
        return candidates[len(candidates)//2]

    def nav_box(root):
        prev, nxt = find(root, 'Previous dates'), find(root, 'Next dates')
        if prev is None or nxt is None:
            raise Blocked('date navigation anchors absent')
        p, n = box(prev), box(nxt)
        x, y, X, Y = p[2], max(p[1], n[1]), n[0], min(p[3], n[3])
        if X-x < 90 or Y <= y:
            raise Blocked('native title row too small')
        return x, y, X, Y

    def rail_box(root):
        rail = [n for n in nodes(root) if n.get('content-desc') == 'Stays' and not n.get('text')]
        if len(rail) != 1:
            raise Blocked('Stays rail not unambiguous')
        x, _, X, _ = grid_box(root)
        _, y, _, Y = box(rail[0])
        return x, y, X, Y

    def drag(bounds, forward, duration):
        x, y, X, Y = bounds
        if not (0 <= x < X <= width and 0 <= y < Y <= height) or X-x < 90 or Y-y < 10:
            raise Blocked('native swipe surface too small')
        lo, hi, mid = x+(X-x)//8, X-(X-x)//8, (y+Y)//2
        a, b = (hi, lo) if forward else (lo, hi)
        ui.shell('input', 'swipe', str(a), str(mid), str(b), str(mid), str(duration))

    def shift(days, count):
        return tuple(d+timedelta(days=count) for d in days)

    def expect(reader, expected, label):
        return ui.wait(label, lambda r: expected if reader(r) == expected else None, timeout=12)

    def gesture(name, surface, reader, before, after, forward, duration):
        root = capture(name+'-before')
        try:
            if reader(root) != before:
                raise Blocked('not at exact expected starting date')
            drag(surface(root), forward, duration)
            expect(reader, after, name)
            results.append({'case': name, 'status': 'PASS', 'expected': [str(x) for x in after]})
        except Blocked as exc:
            results.append({'case': name, 'status': 'BLOCKED', 'reason': str(exc)})
        except Exception as exc:
            results.append({'case': name, 'status': 'FAIL', 'reason': str(exc)})
        finally:
            capture(name+'-after')

    def reset_grid(expected):
        for _ in range(3):
            now = seven(ui.snapshot())
            if now == expected:
                return
            if now is None or (expected[0]-now[0]).days % 7:
                raise Blocked('grid date reset cannot be proven')
            direction = 7 if now[0] < expected[0] else -7
            tap('Next dates' if direction > 0 else 'Previous dates')
            expect(seven, shift(now, direction), 'explicit reset after previous gesture')
        raise Blocked('grid reset exhausted')

    def day_date(root):
        # Date title must be inside the actual native navigation row, not any
        # unrelated event or day label elsewhere on screen.
        x, y, X, Y = nav_box(root)
        possible = []
        for n in nodes(root):
            try:
                nx, ny, NX, NY = box(n)
            except Blocked:
                continue
            if nx < x or NX > X or ny < y or NY > Y:
                continue
            s = n.get('text', '').strip()
            for offset in range(21):
                d = fixture['start'] + timedelta(days=offset)
                if s == f'{d.strftime("%b")} {d.day}':
                    possible.append(d)
        found = set(possible)
        return tuple(found) if len(found) == 1 else None

    def day_box(root):
        _, _, _, bottom = nav_box(root)
        candidates = []
        for n in nodes(root):
            if n.get('scrollable') != 'true':
                continue
            try:
                x, y, X, Y = box(n)
            except Blocked:
                continue
            if y >= bottom and X-x > width//2 and Y-y > height//5:
                candidates.append((x,y,X,Y))
        if len(candidates) != 1:
            raise Blocked('Day detail scroll surface not uniquely bounded')
        return candidates[0]

    safe_emulator = False
    try:
        if os.environ.get('GITHUB_ACTIONS') != 'true':
            raise Blocked('native baseline is restricted to disposable CI')
        devices = [line.split() for line in ui.adb('devices').splitlines()[1:] if line.strip()]
        if len(devices) != 1 or len(devices[0]) != 2 or not devices[0][0].startswith('emulator-') or devices[0][1] != 'device':
            raise Blocked('exactly one connected disposable emulator required')
        if ui.shell('getprop', 'ro.kernel.qemu').strip() != '1':
            raise Blocked('not an Android emulator')
        if f'package:{ui.PACKAGE}' in ui.shell('pm','list','packages',ui.PACKAGE).splitlines():
            raise Blocked('baseline package was already installed')
        safe_emulator = True
        if args.exact_normal1223 and args.apk.stat().st_size != 8552399:
            raise Blocked('signed candidate size differs')
        if ui.digest(args.apk) != expected_pin:
            raise Blocked('signed audit digest differs')
        ui.shell('wm', 'size', f'{width}x{height}')
        ui.shell('wm', 'density', str(density))
        ui.assert_effective_display('size', f'{width}x{height}')
        ui.assert_effective_display('density', str(density))
        ui.adb('install', str(args.apk))
        ui.assert_installed_bytes(expected_pin)
        ui.launch()
        capture('first-launch')
        fixture_date = ui.make_fixture(width, height, open_editor=open_editor)
        if fixture_date != fixture['start'].isoformat():
            raise Blocked('fixture event date differs from trip start')
        ui.tap(ui.visible(ui.TRIP))
        tap('Date range')
        tap('7 days')
        first = ui.wait('seven initially visible native dates', seven, timeout=20)
        if first[0] != fixture['start']:
            raise Blocked('unexpected fixture grid start')
        anchor = shift(first, 7)
        tap('Next dates')
        expect(seven, anchor, 'interior grid page')
        for name, surface in [('grid', grid_box), ('header', nav_box), ('stays', rail_box)]:
            for duration in (220, 500):
                reset_grid(anchor)
                gesture(f'{name}-{duration}-forward', surface, seven, anchor, shift(anchor,7), True, duration)
                reset_grid(shift(anchor,7))
                gesture(f'{name}-{duration}-reverse', surface, seven, shift(anchor,7), anchor, False, duration)
        reset_grid(anchor)
        tap('View: Calendar')
        tap('Day details')
        day0 = ui.wait('native Day title date', day_date, timeout=12)
        tap('Next dates')
        day1 = (day0[0] + timedelta(days=1),)
        expect(day_date, day1, 'Day explicit next')
        tap('Previous dates')
        expect(day_date, day0, 'Day explicit previous')
        gesture('day-body-forward', day_box, day_date, day0, day1, True, 300)
        now = day_date(ui.snapshot())
        if now == day0:
            tap('Next dates')
            expect(day_date, day1, 'explicit reverse start')
        elif now != day1:
            raise Blocked('Day swipe landed on unknown date')
        gesture('day-body-reverse', day_box, day_date, day1, day0, False, 300)
        ui.reset_activity()
        ui.verify_fixture(fixture_date)
        capture('fixture-retained')
        results.append({'case': 'fixture-retained', 'status': 'PASS'})
    except Blocked as exc:
        results.append({'case': 'journey', 'status': 'BLOCKED', 'reason': str(exc)})
    except Exception as exc:
        results.append({'case': 'journey', 'status': 'FAIL', 'reason': str(exc)})
    finally:
        if safe_emulator:
            try:
                capture('final')
            except Exception:
                pass
        (args.out/'result.json').write_text(json.dumps(results, indent=2), encoding='utf-8')
        print(json.dumps(results, indent=2))
    if not results or any(r['status'] != 'PASS' for r in results):
        raise SystemExit(1)

if __name__ == '__main__':
    main()
)
BOUNDS = re.compile(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]$')
PIN = 'f50eafe034470b1054b54ad725d36de53bebb6675b92486f176174f9103b7536'
PIN_1223 = 'b8defc8dc8c0e34c31154b3c5fa03de23fe290719de50492022eb7bf8ca3c0da'

class Blocked(AssertionError):
    pass

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--profile', required=True, choices=['phone', 'tablet'])
    parser.add_argument('--apk', required=True, type=pathlib.Path)
    parser.add_argument('--out', required=True, type=pathlib.Path)
    parser.add_argument('--exact-normal1223', action='store_true')
    args = parser.parse_args()
    expected_pin = PIN_1223 if args.exact_normal1223 else PIN
    args.out.mkdir(parents=True, exist_ok=True)
    width, height, density = ui.display_profile(args.profile)
    results, fixture = [], {}

    def nodes(root):
        return (n for n in root.iter('node') if n.get('package') == ui.PACKAGE)

    def box(node):
        match = BOUNDS.fullmatch(node.get('bounds', ''))
        if not match:
            raise Blocked('native node lacks bounds')
        x, y, X, Y = map(int, match.groups())
        if X <= x or Y <= y:
            raise Blocked('native node empty bounds')
        return x, y, X, Y

    def find(root, label):
        return ui.find(root, label)

    def tap(label):
        ui.tap(ui.visible(label))

    def capture(label):
        root = ui.snapshot()
        ET.ElementTree(root).write(args.out / f'{label}.xml', encoding='utf-8', xml_declaration=True)
        png = subprocess.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True,
                             check=True, timeout=15).stdout
        if not png.startswith(b'\x89PNG\r\n\x1a\n'):
            raise Blocked('native screenshot unavailable')
        (args.out / f'{label}.png').write_bytes(png)
        return root

    def fields(root):
        return sorted((n for n in nodes(root) if n.get('class') == 'android.widget.EditText'
                       and ISO.fullmatch(n.get('text', ''))), key=lambda x: box(x)[1])

    def open_editor(_width, _height):
        tap('Create a trip')
        ui.visible('Plan your trip')
        root = capture('new-trip')
        fs = fields(root)
        # Exact pinned source has two ISO EditTexts in a vertical Column: Start then End.
        # Accessibility sometimes merges the field label into its value. Require
        # exactly two dates with strict vertical order and a system-day start;
        # retain XML and screenshots showing the actual field positions.
        if len(fs) != 2 or box(fs[0])[1] >= box(fs[1])[1]:
            raise Blocked('trip dates cannot be unambiguously identified')
        start, old_end = [n.get('text') for n in fs]
        if start != ui.shell('date', '+%Y-%m-%d').strip():
            raise Blocked('trip default start differs from emulator day')
        d = date.fromisoformat(start)
        if date.fromisoformat(old_end) < d:
            raise Blocked('prefilled date order invalid')
        target = (d + timedelta(days=20)).isoformat()
        ui.tap(fs[1])
        ui.key('KEYCODE_MOVE_END')
        ui.shell('input', 'keyevent', *(['KEYCODE_DEL'] * len(old_end)))
        ui.shell('input', 'text', target)
        ui.hide_keyboard()

        def verified(r):
            values = fields(r)
            return r if len(values) == 2 and [n.get('text') for n in values] == [start, target] else None

        ui.wait('21-day trip fields unchanged/edited', verified, timeout=15)
        capture('trip-dates')
        fixture['start'] = d
        fixture['end'] = date.fromisoformat(target)

    def slots(root):
        groups = defaultdict(dict)
        for n in nodes(root):
            m = SLOT.fullmatch(n.get('content-desc', ''))
            if m:
                try:
                    bounds = box(n)
                except Blocked:
                    continue
                day = date.fromisoformat(m[1])
                existing = groups[m[2]].get(day)
                if existing is not None and existing != bounds:
                    raise Blocked('duplicate date/time nodes with different native bounds')
                groups[m[2]][day] = bounds
        return groups

    def seven(root):
        matches = [tuple(sorted(ds)) for ds in slots(root).values() if len(ds) == 7]
        if not matches:
            return None
        days = matches[0]
        if any(v != days for v in matches) or any(b-a != timedelta(days=1) for a, b in zip(days, days[1:])):
            raise Blocked('ambiguous native grid dates')
        return days

    def grid_box(root):
        candidates = []
        for ds in slots(root).values():
            if len(ds) != 7:
                continue
            b = [ds[d] for d in sorted(ds)]
            y, Y = max(z[1] for z in b), min(z[3] for z in b)
            if Y-y >= 10 and b[-1][2]-b[0][0] >= 90:
                candidates.append((b[0][0], y, b[-1][2], Y))
        if not candidates:
            raise Blocked('no same-hour native grid swipe region')
        return candidates[len(candidates)//2]

    def nav_box(root):
        prev, nxt = find(root, 'Previous dates'), find(root, 'Next dates')
        if prev is None or nxt is None:
            raise Blocked('date navigation anchors absent')
        p, n = box(prev), box(nxt)
        x, y, X, Y = p[2], max(p[1], n[1]), n[0], min(p[3], n[3])
        if X-x < 90 or Y <= y:
            raise Blocked('native title row too small')
        return x, y, X, Y

    def rail_box(root):
        rail = [n for n in nodes(root) if n.get('content-desc') == 'Stays' and not n.get('text')]
        if len(rail) != 1:
            raise Blocked('Stays rail not unambiguous')
        x, _, X, _ = grid_box(root)
        _, y, _, Y = box(rail[0])
        return x, y, X, Y

    def drag(bounds, forward, duration):
        x, y, X, Y = bounds
        if not (0 <= x < X <= width and 0 <= y < Y <= height) or X-x < 90 or Y-y < 10:
            raise Blocked('native swipe surface too small')
        lo, hi, mid = x+(X-x)//8, X-(X-x)//8, (y+Y)//2
        a, b = (hi, lo) if forward else (lo, hi)
        ui.shell('input', 'swipe', str(a), str(mid), str(b), str(mid), str(duration))

    def shift(days, count):
        return tuple(d+timedelta(days=count) for d in days)

    def expect(reader, expected, label):
        return ui.wait(label, lambda r: expected if reader(r) == expected else None, timeout=12)

    def gesture(name, surface, reader, before, after, forward, duration):
        root = capture(name+'-before')
        try:
            if reader(root) != before:
                raise Blocked('not at exact expected starting date')
            drag(surface(root), forward, duration)
            expect(reader, after, name)
            results.append({'case': name, 'status': 'PASS', 'expected': [str(x) for x in after]})
        except Blocked as exc:
            results.append({'case': name, 'status': 'BLOCKED', 'reason': str(exc)})
        except Exception as exc:
            results.append({'case': name, 'status': 'FAIL', 'reason': str(exc)})
        finally:
            capture(name+'-after')

    def reset_grid(expected):
        for _ in range(3):
            now = seven(ui.snapshot())
            if now == expected:
                return
            if now is None or (expected[0]-now[0]).days % 7:
                raise Blocked('grid date reset cannot be proven')
            direction = 7 if now[0] < expected[0] else -7
            tap('Next dates' if direction > 0 else 'Previous dates')
            expect(seven, shift(now, direction), 'explicit reset after previous gesture')
        raise Blocked('grid reset exhausted')

    def day_date(root):
        # Date title must be inside the actual native navigation row, not any
        # unrelated event or day label elsewhere on screen.
        x, y, X, Y = nav_box(root)
        possible = []
        for n in nodes(root):
            try:
                nx, ny, NX, NY = box(n)
            except Blocked:
                continue
            if nx < x or NX > X or ny < y or NY > Y:
                continue
            s = n.get('text', '').strip()
            for offset in range(21):
                d = fixture['start'] + timedelta(days=offset)
                if s == f'{d.strftime("%b")} {d.day}':
                    possible.append(d)
        found = set(possible)
        return tuple(found) if len(found) == 1 else None

    def day_box(root):
        _, _, _, bottom = nav_box(root)
        candidates = []
        for n in nodes(root):
            if n.get('scrollable') != 'true':
                continue
            try:
                x, y, X, Y = box(n)
            except Blocked:
                continue
            if y >= bottom and X-x > width//2 and Y-y > height//5:
                candidates.append((x,y,X,Y))
        if len(candidates) != 1:
            raise Blocked('Day detail scroll surface not uniquely bounded')
        return candidates[0]

    safe_emulator = False
    try:
        if os.environ.get('GITHUB_ACTIONS') != 'true':
            raise Blocked('native baseline is restricted to disposable CI')
        devices = [line.split() for line in ui.adb('devices').splitlines()[1:] if line.strip()]
        if len(devices) != 1 or len(devices[0]) != 2 or not devices[0][0].startswith('emulator-') or devices[0][1] != 'device':
            raise Blocked('exactly one connected disposable emulator required')
        if ui.shell('getprop', 'ro.kernel.qemu').strip() != '1':
            raise Blocked('not an Android emulator')
        if f'package:{ui.PACKAGE}' in ui.shell('pm','list','packages',ui.PACKAGE).splitlines():
            raise Blocked('baseline package was already installed')
        safe_emulator = True
        if args.exact_normal1223 and args.apk.stat().st_size != 8552399:
            raise Blocked('signed candidate size differs')
        if ui.digest(args.apk) != expected_pin:
            raise Blocked('signed audit digest differs')
        ui.shell('wm', 'size', f'{width}x{height}')
        ui.shell('wm', 'density', str(density))
        ui.assert_effective_display('size', f'{width}x{height}')
        ui.assert_effective_display('density', str(density))
        ui.adb('install', str(args.apk))
        ui.assert_installed_bytes(expected_pin)
        ui.launch()
        capture('first-launch')
        fixture_date = ui.make_fixture(width, height, open_editor=open_editor)
        if fixture_date != fixture['start'].isoformat():
            raise Blocked('fixture event date differs from trip start')
        ui.tap(ui.visible(ui.TRIP))
        tap('Date range')
        tap('7 days')
        first = ui.wait('seven initially visible native dates', seven, timeout=20)
        if first[0] != fixture['start']:
            raise Blocked('unexpected fixture grid start')
        anchor = shift(first, 7)
        tap('Next dates')
        expect(seven, anchor, 'interior grid page')
        for name, surface in [('grid', grid_box), ('header', nav_box), ('stays', rail_box)]:
            for duration in (220, 500):
                reset_grid(anchor)
                gesture(f'{name}-{duration}-forward', surface, seven, anchor, shift(anchor,7), True, duration)
                reset_grid(shift(anchor,7))
                gesture(f'{name}-{duration}-reverse', surface, seven, shift(anchor,7), anchor, False, duration)
        reset_grid(anchor)
        tap('View: Calendar')
        tap('Day details')
        day0 = ui.wait('native Day title date', day_date, timeout=12)
        tap('Next dates')
        day1 = (day0[0] + timedelta(days=1),)
        expect(day_date, day1, 'Day explicit next')
        tap('Previous dates')
        expect(day_date, day0, 'Day explicit previous')
        gesture('day-body-forward', day_box, day_date, day0, day1, True, 300)
        now = day_date(ui.snapshot())
        if now == day0:
            tap('Next dates')
            expect(day_date, day1, 'explicit reverse start')
        elif now != day1:
            raise Blocked('Day swipe landed on unknown date')
        gesture('day-body-reverse', day_box, day_date, day1, day0, False, 300)
        ui.reset_activity()
        ui.verify_fixture(fixture_date)
        capture('fixture-retained')
        results.append({'case': 'fixture-retained', 'status': 'PASS'})
    except Blocked as exc:
        results.append({'case': 'journey', 'status': 'BLOCKED', 'reason': str(exc)})
    except Exception as exc:
        results.append({'case': 'journey', 'status': 'FAIL', 'reason': str(exc)})
    finally:
        if safe_emulator:
            try:
                capture('final')
            except Exception:
                pass
        (args.out/'result.json').write_text(json.dumps(results, indent=2), encoding='utf-8')
        print(json.dumps(results, indent=2))
    if not results or any(r['status'] != 'PASS' for r in results):
        raise SystemExit(1)

if __name__ == '__main__':
    main()
