"""Real system-picker export and restore on disposable exact-APK AVDs only."""
import hashlib
import io
import os
import pathlib
import re
import struct
import subprocess
import time
import xml.etree.ElementTree as ET

from preview_cross_install_lab import DIGESTS, PKG, avd, install, verify_backup

SOURCE = "Cross-install export"
SENTINELS = {"719": ("Source sentinel", "Porto"), "768": ("Target sentinel", "Madrid")}
START, END, PLAN = "2027-02-08", "2027-02-09", "Synthetic picnic"
PICKERS = {"com.google.android.documentsui", "com.android.documentsui"}
NAME = "vuelty-cross-install-test.vueltybackup"
DOWNLOAD = "/sdcard/Download/" + NAME
DUMP = "/sdcard/vuelty-cross-install.xml"

class Lab:
    def __init__(self, serial):
        self.serial = serial

    def run(self, *args, binary=False):
        return subprocess.run(["adb", "-s", self.serial, *args], capture_output=True,
                              check=True, timeout=25, text=not binary).stdout

    def launch(self):
        assert "Status: ok" in self.run("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity")

    def tree(self):
        self.run("shell", "uiautomator", "dump", DUMP)
        return ET.fromstring(self.run("exec-out", "cat", DUMP))

    def nodes(self):
        return list(self.tree().iter("node"))

    def lookup(self, labels, packages, *, partial=False, edit=False):
        for n in self.nodes():
            if n.get("package") not in packages:
                continue
            if edit and n.get("class") != "android.widget.EditText":
                continue
            values = (n.get("text", ""), n.get("content-desc", ""))
            if any((label in v if partial else label == v) for label in labels for v in values):
                return n
        return None

    def scroll(self):
        screen = self.run("shell", "wm", "size").strip().splitlines()[-1]
        w, h = map(int, re.search(r"(\d+)x(\d+)", screen).groups())
        self.run("shell", "input", "swipe", str(w//2), str(h*4//5), str(w//2), str(h//3), "350")

    def wait(self, *labels, packages=(PKG,), partial=False, edit=False, scroll=False):
        deadline = time.monotonic() + 42
        moves = 0
        while time.monotonic() < deadline:
            try:
                node = self.lookup(labels, packages, partial=partial, edit=edit)
                if node is not None:
                    return node
                if scroll and moves < 3:
                    self.scroll()
                    moves += 1
            except (subprocess.SubprocessError, ET.ParseError):
                pass
            time.sleep(.35)
        visible = [(n.get("text"), n.get("content-desc"), n.get("resource-id"), n.get("class"))
                   for n in self.nodes() if n.get("package") in set(packages) | PICKERS and
                   (n.get("text") or n.get("content-desc") or n.get("clickable") == "true")][:45]
        raise AssertionError(f"No visible control: {labels}; synthetic window: {visible}")

    def tap_node(self, node):
        x1,y1,x2,y2 = map(int, re.findall(r"\d+", node.get("bounds", "")))
        assert x2>x1 and y2>y1
        self.run("shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2))

    def tap(self, *labels, **kwargs):
        self.tap_node(self.wait(*labels, **kwargs))

    def back(self):
        self.run("shell", "input", "keyevent", "KEYCODE_BACK")

    def field(self, index, *labels):
        node = self.lookup(labels, (PKG,), partial=True, edit=True)
        if node is not None:
            return node
        fields = [n for n in self.nodes() if n.get("package") == PKG and
                  n.get("class") == "android.widget.EditText"]
        if len(fields) <= index:
            raise AssertionError(f"Missing editable control {labels}")
        return fields[index]

    def fill(self, node, value):
        self.tap_node(node)
        # Compose did not consistently handle Ctrl+A on the second trip form.
        self.run("shell", "input", "keyevent", "KEYCODE_MOVE_END")
        count = len(node.get("text", ""))
        if count:
            self.run("shell", "input", "keyevent", *(["67"] * count))
        self.run("shell", "input", "text", value.replace(" ", "%s"))
        if node.get("package") not in PICKERS or "mInputShown=true" in self.run("shell", "dumpsys", "input_method"):
            self.back()

    def create_trip(self, title, city):
        print("Creating local fixture through trip form", flush=True)
        self.tap("New trip", "Create trip", "New Trip", "Create a trip", "Plan a trip")
        self.wait("Plan your trip")
        self.fill(self.field(0, "Destination", "Destinations"), city)
        self.fill(self.field(1, "Trip name"), title)
        self.fill(self.field(2, "Start (YYYY-MM-DD)"), START)
        self.fill(self.field(3, "End (YYYY-MM-DD)"), END)
        self.tap("Open trip calendar", scroll=True)
        self.wait("Add event")

    def create_plan(self, title):
        print("Adding an ordinary local plan", flush=True)
        self.tap("Add event")
        self.wait("Event editor")
        self.fill(self.field(0, "Title"), title)
        self.fill(self.field(1, "Date (YYYY-MM-DD)"), END)
        self.tap("Save event", scroll=True)
        self.wait("Add event")

    def home(self, title):
        self.tap(title)
        self.wait("Your trips")

    def check_card(self, title, city):
        self.wait(title, partial=True)
        cards = self.nodes()
        assert sum(title in n.get("text", "") for n in cards if n.get("package")==PKG)==1
        assert any(city in n.get("text", "") for n in cards if n.get("package")==PKG)

    def open_picker_downloads(self):
        if not self.lookup(("Downloads",), PICKERS):
            self.tap("Show roots", "Open navigation drawer", packages=PICKERS)
        self.tap("Downloads", packages=PICKERS)

    def choose_backup(self):
        self.wait(NAME, packages=PICKERS, partial=True)
        tree = self.tree()
        parents = {child: parent for parent in tree.iter("node") for child in parent}
        label = next((n for n in tree.iter("node") if n.get("package") in PICKERS
                      and n.get("text") == NAME), None)
        if label is None:
            raise AssertionError("The exact synthetic backup filename is not visible")
        row = label
        while row in parents and row.get("clickable") != "true":
            row = parents[row]
        if row.get("clickable") != "true" or row.get("enabled") != "true":
            raise AssertionError(f"Document row is not selectable: {row.attrib}")
        self.tap_node(row)
        # Some DocumentsUI configurations first select the document, then
        # expose an explicit Open confirmation. A regular result goes straight
        # back to Vuelty instead. Never pick a different document.
        open_button = self.lookup(("Open", "OPEN"), PICKERS)
        if open_button is not None and open_button.get("enabled") == "true":
            self.tap_node(open_button)
        self.wait("Trip backup preview")

def assert_fixture(data):
    verify_backup(data)
    stream = io.BytesIO(data)
    def num(fmt):
        return struct.unpack(fmt, stream.read(struct.calcsize(fmt)))[0]
    def string():
        count = num(">H")
        raw = stream.read(count)
        assert len(raw)==count
        return raw.decode("ascii")
    assert (string(), num(">i")) == ("VUELTY-TRIP", 1)
    assert [string() for _ in range(4)] == [SOURCE, "Lisbon", START, END]
    assert num(">i") == 1
    assert num(">i") >= 0
    assert [string() for _ in range(3)] == [PLAN, END, "12:00"]
    # No additional events or opaque extension data after the single plan.
    for _ in range(3):
        string()
    assert stream.read() == b""

def main():
    build = os.environ["LAB_BUILD"]
    path = pathlib.Path(os.environ["RUNNER_TEMP"])
    group = path / ("source" if build=="719" else "target")
    apk = group / "Vuelty-Preview" / os.environ["LAB_APK_FILENAME"]
    assert hashlib.sha256(apk.read_bytes()).hexdigest() == DIGESTS[0 if build=="719" else 1]
    listed = subprocess.run(["adb","devices"],capture_output=True,text=True,check=True,timeout=15).stdout
    devices = [l.split()[0] for l in listed.splitlines()[1:] if l.endswith("\tdevice")]
    assert len(devices)==1 and avd(devices[0])==f"vuelty-cross-install-{build}"
    lab = Lab(devices[0])
    install(devices[0], apk)
    lab.launch()
    lab.wait("Your trips")
    sentinel, city = SENTINELS[build]
    lab.create_trip(sentinel, city)
    lab.home(sentinel)
    lab.check_card(sentinel, city)
    staged = path / NAME
    if build=="719":
        lab.create_trip(SOURCE, "Lisbon")
        lab.create_plan(PLAN)
        lab.tap("Import")
        lab.tap("Save trip backup")
        lab.tap("Choose save location")
        lab.open_picker_downloads()
        lab.fill(lab.wait("Vuelty-trip.vueltybackup", packages=PICKERS, edit=True), NAME)
        lab.tap("Save", "SAVE", packages=PICKERS)
        lab.wait("Save trip backup")
        data = lab.run("exec-out","head","-c","524289",DOWNLOAD,binary=True)
        assert_fixture(data)
        with staged.open("xb") as out:
            out.write(data)
        lab.tap("Your trips")
        lab.check_card(sentinel, city)
        print("PASS: real local document picker exported exactly the synthetic trip and plan")
    else:
        data = staged.read_bytes()
        assert_fixture(data)
        subprocess.run(["adb","-s",devices[0],"push",str(staged),DOWNLOAD],check=True,timeout=30)
        assert lab.run("exec-out","head","-c","524289",DOWNLOAD,binary=True)==data
        lab.run("shell","am","broadcast","-a","android.intent.action.MEDIA_SCANNER_SCAN_FILE","-d","file://"+DOWNLOAD)
        for choice in ("Cancel", "Create new trip"):
            lab.tap("Preview trip backup")
            lab.open_picker_downloads()
            lab.choose_backup()
            lab.wait(PLAN, partial=True, scroll=True)
            lab.tap("Review restore", scroll=True)
            lab.wait("Restore as a new trip?")
            lab.tap(choice)
            if choice=="Cancel":
                # Review replaces the preview; Cancel dismisses the confirmation to home.
                lab.wait("Your trips")
                assert lab.lookup(("Restore as a new trip?", "Trip backup preview"), (PKG,)) is None
                lab.check_card(sentinel, city)
                assert lab.lookup((SOURCE,), (PKG,), partial=True) is None
                print("PASS: cancel did not restore a trip")
        lab.check_card(SOURCE, "Lisbon")
        lab.check_card(sentinel, city)
        lab.run("shell","am","force-stop",PKG)
        lab.launch()
        if lab.lookup(("Your trips",), (PKG,)) is None:
            lab.home(SOURCE)
        lab.check_card(SOURCE,"Lisbon")
        lab.check_card(sentinel,city)
        lab.tap(SOURCE,partial=True)
        lab.wait("Add event")
        lab.wait(PLAN,partial=True,scroll=True)
        print("PASS: one restored synthetic trip, plan and original sentinel survive reopen")

if __name__=="__main__":
    main()
