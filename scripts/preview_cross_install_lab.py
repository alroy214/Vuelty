"""Test-only lab helper for Vuelty issue #148. Never installs on hardware."""
import argparse
import hashlib
import pathlib
import re
import subprocess

PKG = "com.vuelty.travel"
FIXTURE = "vuelty-cross-install-test.vueltybackup"
DIGESTS = (
    "958def6f1ee39a2dfbb19c7476a8dde3df07f54277faa0fd9e5a7bee20689f59",
    "a87f0f6e78a4c69262e633b09b634dc7f05bcd879220f0aee0981779e663e162",
)
DEST = "/sdcard/Download/" + FIXTURE

def run(*args, binary=False):
    return subprocess.run(args, capture_output=True, check=True,
                          timeout=120, text=not binary).stdout

def verify(paths):
    for path, expected in zip(paths, DIGESTS, strict=True):
        if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
            raise ValueError("Not the exact approved CI artifact: " + str(path))

def adb(serial, *args, binary=False):
    return run("adb", "-s", serial, *args, binary=binary)

def avd(serial):
    if not re.fullmatch(r"emulator-\d+", serial):
        raise ValueError("Only a local disposable Android emulator is allowed")
    if adb(serial, "shell", "getprop", "ro.kernel.qemu").strip() != "1":
        raise ValueError("Not an emulator")
    if adb(serial, "shell", "getprop", "sys.boot_completed").strip() != "1":
        raise ValueError("Emulator did not finish booting")
    name = adb(serial, "emu", "avd", "name").splitlines()[0].strip()
    if not name.startswith("vuelty-cross-install-"):
        raise ValueError("Use fresh, dedicated vuelty-cross-install-* AVDs")
    return name

def install(serial, apk):
    packages = adb(serial, "shell", "pm", "list", "packages", PKG).splitlines()
    if "package:" + PKG in packages:
        raise ValueError("Vuelty already installed; use a clean disposable AVD")
    if "Success" not in adb(serial, "install", str(apk)):
        raise ValueError("APK install failed")

def verify_backup(data):
    if not (14 < len(data) <= 512 * 1024):
        raise ValueError("Invalid backup size")
    if not data.startswith(b"\x00\x0bVUELTY-TRIP\x00\x00\x00\x01"):
        raise ValueError("Unexpected magic or backup version")
    if any(value not in data for value in (b"Cross-install export", b"Lisbon", b"Synthetic picnic")):
        raise ValueError("Expected only the dedicated synthetic fixture")

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("verify", "install", "transfer"))
    parser.add_argument("older", type=pathlib.Path)
    parser.add_argument("newer", type=pathlib.Path)
    parser.add_argument("--source")
    parser.add_argument("--target")
    args = parser.parse_args()
    verify((args.older, args.newer))
    if args.mode == "verify":
        print("Exact 719 and 768 CI APK bytes verified; no device touched.")
        return
    if not args.source or not args.target or args.source == args.target:
        parser.error("Different --source and --target AVD serials are required.")
    if avd(args.source) == avd(args.target):
        parser.error("Use two distinct, clean AVDs.")
    if args.mode == "install":
        # Validate both first, so a used target never causes a partial setup.
        for serial in (args.source, args.target):
            packages = adb(serial, "shell", "pm", "list", "packages", PKG)
            if "package:" + PKG in packages.splitlines():
                raise ValueError("Existing Vuelty install; refusing lab setup")
        install(args.source, args.older)
        install(args.target, args.newer)
        print("Exact APKs installed separately; no upgrade or re-signing.")
    else:
        data = adb(args.source, "exec-out", "head", "-c", "524289", DEST, binary=True)
        verify_backup(data)
        original = adb(args.target, "shell", "ls", "-1", "/sdcard/Download")
        if FIXTURE in original.splitlines():
            raise ValueError("Refusing to overwrite an existing backup")
        subprocess.run(["adb", "-s", args.target, "shell", "-T", "cat > " + DEST],
                       input=data, capture_output=True, timeout=30, check=True)
        if adb(args.target, "exec-out", "cat", DEST, binary=True) != data:
            raise ValueError("Transferred bytes differ from export")
        adb(args.target, "shell", "am", "broadcast", "-a",
            "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", "file://" + DEST)
        print("Only the synthetic trip backup was copied and verified.")

if __name__ == "__main__":
    main()
