#!/usr/bin/env python3
"""Read-only acceptance preflight. Does not publish, sign, or install either APK."""
import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.error import HTTPError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

FEED = "https://api.github.com/repos/alroy214/Vuelty/releases?per_page=20"
ORIGIN = "https://github.com/alroy214/Vuelty/releases/download/"
APK_ID = "com.vuelty.travel.preview"
DIGEST = re.compile(r"[0-9a-f]{64}")
TAG = re.compile(r"main-preview-([1-9][0-9]{0,8})")
VERSION_PART = r"(?:0|[1-9][0-9]{0,5})"
APK = re.compile(rf"Vuelty-Preview-v({VERSION_PART}\.{VERSION_PART}\.{VERSION_PART})-build-([1-9][0-9]{{0,8}})\.apk")


class RejectRedirects(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read(url, size, asset=False, expected_size=None, sink=None):
    opener = build_opener(RejectRedirects())
    for hop in range(2):
        try:
            headers = {"Accept-Encoding": "identity"}
            if not asset:
                require(url == FEED, "Unexpected release metadata URL")
                # Optional Actions contents:read credential is metadata-only; public asset requests stay anonymous.
                token = os.environ.get("VUELTY_RELEASE_FEED_TOKEN")
                if token:
                    headers["Authorization"] = "Bearer " + token
                    headers["Accept"] = "application/vnd.github+json"
            with opener.open(Request(url, headers=headers), timeout=15) as reply:
                require(reply.status == 200, "Expected HTTP 200")
                if not asset:
                    require(reply.headers.get_content_type() in ("application/json", "application/vnd.github+json"),
                            "Unexpected release response content type")
                read_bytes = 0
                blocks = []
                while read_bytes <= size:
                    block = reply.read(min(1048576, size + 1 - read_bytes))
                    if not block:
                        break
                    read_bytes += len(block)
                    require(read_bytes <= size, "Response exceeds its expected bound")
                    if sink is None:
                        blocks.append(block)
                    else:
                        sink.write(block)
                require(expected_size is None or read_bytes == expected_size, "Asset length mismatch")
                return b"".join(blocks)
        except HTTPError as error:
            if not asset or hop or error.code not in (301, 302, 303, 307, 308):
                raise
            location = error.headers.get("Location", "")
            next_url = urlsplit(location)
            require(next_url.scheme == "https" and next_url.netloc == "release-assets.githubusercontent.com"
                    and next_url.path.startswith("/") and not next_url.fragment,
                    "Unexpected release asset redirect")
            url = location
    raise ValueError("Invalid redirect chain")


def offers(releases):
    require(isinstance(releases, list) and len(releases) <= 20, "Invalid release list")
    for release in releases:
        if not isinstance(release, dict) or release.get("draft") is not False or release.get("prerelease") is not True:
            continue
        tag = str(release.get("tag_name", ""))
        match = TAG.fullmatch(tag)
        assets = release.get("assets")
        if not match or not isinstance(assets, list) or len(assets) > 20 or not all(
            isinstance(a, dict) and isinstance(a.get("name"), str)
            and isinstance(a.get("browser_download_url"), str)
            and type(a.get("size")) is int for a in assets
        ):
            continue
        apks = [a for a in assets if a["name"].lower().endswith(".apk")]
        sums = [a for a in assets if a["name"] == "SHA256SUMS.txt"]
        if len(apks) != 1 or len(sums) != 1:
            continue
        apk, sums_file = apks[0], sums[0]
        named = APK.fullmatch(apk["name"])
        if not named or named.group(2) != match.group(1):
            continue
        if not (0 < apk["size"] <= 128 * 1024 * 1024 and 0 < sums_file["size"] <= 8192):
            continue
        if any(a["browser_download_url"] != ORIGIN + tag + "/" + a["name"] for a in (apk, sums_file)):
            continue
        yield int(match.group(1)), named.group(1), apk, sums_file


def validate_asset(entry, expected_hash, expected_signer, root):
    build, version, apk, sums = entry
    manifest = read(sums["browser_download_url"], sums["size"], asset=True, expected_size=sums["size"])
    require(manifest.decode("ascii").removesuffix("\n").removesuffix("\r") == expected_hash + "  " + apk["name"],
            f"Build {build}: publisher checksum and pinned digest differ")
    local = root / apk["name"]
    with local.open("xb") as out:
        read(apk["browser_download_url"], apk["size"], asset=True, expected_size=apk["size"], sink=out)
    with local.open("rb") as fp:
        require(hashlib.file_digest(fp, "sha256").hexdigest() == expected_hash, f"Build {build}: APK digest mismatch")
    certs = subprocess.check_output(["apksigner", "verify", "--print-certs", str(local)], text=True)
    signers = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$", certs, re.MULTILINE)
    require(signers == [expected_signer], f"Build {build}: APK is not signed by the one pinned release certificate")
    manifest = subprocess.check_output(["aapt", "dump", "badging", str(local)], text=True)
    id_line = re.search(r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'", manifest, re.MULTILINE)
    require(id_line and id_line.groups() == (APK_ID, str(build + 3), version + "-preview"),
            f"Build {build}: package or Android version mismatch")
    return dict(tag=f"main-preview-{build}", version_code=build + 3, version_name=version + "-preview",
                sha256=expected_hash, asset=apk["browser_download_url"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--probe", action="store_true", help="list exact feed offers without downloading APKs")
    mode.add_argument("--baseline", type=int, help="approved baseline main-preview build number")
    parser.add_argument("--target", type=int)
    parser.add_argument("--baseline-sha256")
    parser.add_argument("--target-sha256")
    parser.add_argument("--signer-sha256")
    args = parser.parse_args()
    if not args.probe:
        require(args.target is not None and 0 < args.baseline < args.target, "Expected increasing approved build numbers")
        for value in (args.baseline_sha256, args.target_sha256, args.signer_sha256):
            require(isinstance(value, str) and DIGEST.fullmatch(value), "Expected independent lowercase SHA-256 pins")
        require(args.baseline_sha256 != args.target_sha256, "Expected different APK bytes")
    entries = list(offers(json.loads(read(FEED, 2 * 1024 * 1024))))
    if args.probe:
        print(json.dumps({"matching_main_preview_tags": [f"main-preview-{item[0]}" for item in entries]}))
        require(bool(entries), "No compatible public server feed entry; acceptance cannot start")
        return
    base = [e for e in entries if e[0] == args.baseline]
    latest = [e for e in entries if e[0] == max(x[0] for x in entries)] if entries else []
    require(len(base) == 1 and len(latest) == 1 and latest[0][0] == args.target,
            "Baseline missing/ambiguous or app's latest offer does not match the exact approved target")
    with TemporaryDirectory(prefix="vuelty-preview-acceptance-") as temp:
        path = Path(temp)
        print(json.dumps({
            "package": APK_ID, "signer_sha256": args.signer_sha256,
            "baseline": validate_asset(base[0], args.baseline_sha256, args.signer_sha256, path),
            "target": validate_asset(latest[0], args.target_sha256, args.signer_sha256, path),
            "verified": "assets only; phone and tablet in-app installation not run",
        }, indent=2))


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        print(f"Vuelty upgrade acceptance blocked: {error}", file=sys.stderr)
        sys.exit(1)
