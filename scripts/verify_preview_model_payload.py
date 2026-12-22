#!/usr/bin/env python3
"""Read-only APK payload preflight; identity, signature and source pins remain separate."""

import argparse
import io
import zipfile


WEIGHTS = (".litertlm", ".tflite", ".gguf", ".safetensors")
ARM64_ENGINE = "lib/arm64-v8a/liblitertlm_jni.so"


def verify(apk, mode):
    if mode not in ("none", "preview", "lab"):
        raise ValueError("Unsupported model runtime mode")
    with zipfile.ZipFile(apk) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise ValueError("Duplicate APK entries")
        if any(name.lower().endswith(WEIGHTS) for name in names):
            raise ValueError("Unexpected bundled model weights")
        if mode == "none":
            if any("litertlm" in name.lower() for name in names):
                raise ValueError("Unexpected model runtime in engine-free APK")
            return
        if ARM64_ENGINE not in names:
            raise ValueError("Missing ARM64 local model engine")
        # Only payload presence and ELF framing are proven here, not inference.
        for name in names:
            if name.startswith("lib/") and name.endswith("/liblitertlm_jni.so"):
                with archive.open(name) as engine:
                    if engine.read(4) != b"\x7fELF":
                        raise ValueError("Invalid native engine framing")


def self_test():
    def fixture(entries):
        data = io.BytesIO()
        with zipfile.ZipFile(data, "w") as archive:
            for name, payload in entries.items():
                archive.writestr(name, payload)
        data.seek(0)
        return data

    unsigned = {"AndroidManifest.xml": b"fixture"}
    enabled = dict(unsigned, **{ARM64_ENGINE: b"\x7fELFfixture"})
    verify(fixture(unsigned), "none")
    verify(fixture(enabled), "preview")
    verify(fixture(enabled), "lab")
    rejected = [
        (enabled, "none"),
        (unsigned, "preview"),
        (dict(unsigned, **{ARM64_ENGINE: b"not ELF"}), "preview"),
        (dict(enabled, **{"assets/qwen.litertlm": b"weight"}), "preview"),
        (dict(unsigned, **{"assets/weights.GGUF": b"weight"}), "none"),
    ]
    for entries, mode in rejected:
        try:
            verify(fixture(entries), mode)
        except ValueError:
            continue
        raise AssertionError(f"Unaccepted fixture was permitted for {mode}")
    print("8 synthetic APK payload assertions passed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--self-test", action="store_true")
    parser.add_argument("--mode", choices=("none", "preview", "lab"))
    parser.add_argument("apk", nargs="?")
    args = parser.parse_args()
    if args.self_test and args.apk is None and args.mode is None:
        self_test()
        return
    if args.self_test or args.apk is None or args.mode is None:
        parser.error("supply --self-test alone or --mode MODE APK")
    try:
        verify(args.apk, args.mode)
    except (ValueError, OSError, zipfile.BadZipFile) as error:
        parser.exit(1, f"APK payload rejected: {error}\n")
    print(f"Model payload preflight passed: {args.mode} (no bundled weights)")


if __name__ == "__main__":
    main()
