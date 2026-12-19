"""Hosted first-stage proof: actual APK, independent clean AVD, app home."""
import argparse
import hashlib
import os
import pathlib
import subprocess
import time
import xml.etree.ElementTree as ET

from preview_cross_install_lab import DIGESTS, PKG, avd, install

DUMP = "/sdcard/vuelty-cross-install-home.xml"

def run(*args):
    return subprocess.run(args, capture_output=True, check=True,
                          timeout=25, text=True).stdout

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--verify-only", action="store_true")
    args = parser.parse_args()
    build = os.environ["LAB_BUILD"]
    apk = pathlib.Path(os.environ["RUNNER_TEMP"]) / "vuelty-exact-apk" / "Vuelty-Preview" / os.environ["LAB_APK_FILENAME"]
    expected = dict(zip(("719", "768"), DIGESTS, strict=True))[build]
    if hashlib.sha256(apk.read_bytes()).hexdigest() != expected:
        raise ValueError("Exact APK digest mismatch")
    print(f"Exact Vuelty Preview {build} APK SHA-256 verified.")
    if args.verify_only:
        return
    devices = run("adb", "devices").splitlines()[1:]
    serials = [line.split()[0] for line in devices if line.endswith("\tdevice")]
    if len(serials) != 1 or avd(serials[0]) != f"vuelty-cross-install-{build}":
        raise ValueError("Expected one dedicated fresh lab AVD")
    serial = serials[0]
    prefix = ("adb", "-s", serial)
    install(serial, apk)
    launch = run(*prefix, "shell", "am", "start", "-W", "-n", PKG + "/.MainActivity")
    if "Status: ok" not in launch:
        raise AssertionError("Normal app launch failed")
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        try:
            run(*prefix, "shell", "uiautomator", "dump", DUMP)
            xml = run(*prefix, "exec-out", "cat", DUMP)
            nodes = ET.fromstring(xml).iter("node")
            labels = {n.get("text") for n in nodes if n.get("package") == PKG}
            if labels & {"Your trips", "Explore an optional sample trip"}:
                print(f"PASS: {build} original APK installed and trips home opened.")
                return
        except (subprocess.SubprocessError, ET.ParseError):
            time.sleep(1)
    raise AssertionError("Vuelty trips home was not visible on the clean AVD")

if __name__ == "__main__":
    main()
