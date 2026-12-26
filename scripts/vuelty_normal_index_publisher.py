#!/usr/bin/env python3
"""Protected Normal publisher helper. Never creates releases or credentials.
Only reviewed main workflows may invoke the routine CAS or separately approved one-time bootstrap.
The historical bootstrap creates one exact orphan ref, never replaces an existing ref.
"""
import argparse
import base64
import hashlib
import json
import os
import re
import subprocess
import sys
import time
from pathlib import Path

REPO = "repos/alroy214/Vuelty"
REF = "refs/heads/preview-release-feed"
FILE = "normal-preview-index-v1.json"
ORIGIN = "https://github.com/alroy214/Vuelty/releases/download/"
SIGNER = "5ed9ec9592fec30042bae9b576120d7052b0acdf487f5d33d40b97830fe440fa"
BOOTSTRAP = (1221, "81da3df830803fd9fa7fd041ffcd25a9205caf6b", "0.3.0",
    8499151, "c49aa7d262044dbc9fac4c9e5bef881afa6b265464ca832043603162f0c90887",
    103, "dc1a9f417c2ecfc464091b528e743d6481837c937f8554f0ffa82fe822b702e6")
KEYS = ("schema", "repository", "channel", "generatedAt", "source", "build", "version", "versionCode",
    "tag", "apkName", "apkUrl", "apkBytes", "apkSha256", "checksumsName", "checksumsUrl", "checksumsBytes", "checksumsSha256")
SHA = re.compile(r"[a-f0-9]{64}")
GIT_SHA = re.compile(r"[a-f0-9]{40}")
VERSION = re.compile(r"(?:0|[1-9][0-9]{0,5})\.(?:0|[1-9][0-9]{0,5})\.(?:0|[1-9][0-9]{0,5})")


def require(condition, detail):
    if not condition:
        raise ValueError(detail)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def git_blob_sha(data):
    return hashlib.sha1(f"blob {len(data)}\0".encode("ascii") + data).hexdigest()


def canonical(build, source, version, apk_bytes, apk_sha, sum_bytes, sum_sha, generated):
    require(type(build) is int and 0 < build <= 999999999, "Invalid build")
    require(type(generated) is int and 0 < generated <= 99999999999, "Invalid generation")
    require(isinstance(source, str) and GIT_SHA.fullmatch(source), "Invalid source")
    require(isinstance(version, str) and VERSION.fullmatch(version), "Invalid version")
    require(type(apk_bytes) is int and 0 < apk_bytes <= 128 * 1024 * 1024, "Invalid APK size")
    require(type(sum_bytes) is int and 0 < sum_bytes <= 8192, "Invalid checksum size")
    require(all(isinstance(x, str) and SHA.fullmatch(x) for x in (apk_sha, sum_sha)) and apk_sha != sum_sha, "Invalid asset digest")
    tag = f"main-preview-{build}"
    name = f"Vuelty-Preview-v{version}-build-{build}.apk"
    root = ORIGIN + tag + "/"
    row = dict(zip(KEYS, (1, "alroy214/Vuelty", "normal", generated, source, build, version, build+3,
        tag, name, root+name, apk_bytes, apk_sha, "SHA256SUMS.txt", root+"SHA256SUMS.txt", sum_bytes, sum_sha)))
    return json.dumps(row, separators=(",", ":"), ensure_ascii=True).encode("ascii") + b"\n"


def read_index(data):
    require(isinstance(data, bytes) and 0 < len(data) <= 65536, "Invalid index size")
    row = json.loads(data.decode("ascii"))
    require(isinstance(row, dict) and tuple(row) == KEYS, "Invalid index fields")
    expected = canonical(row["build"], row["source"], row["version"], row["apkBytes"], row["apkSha256"],
        row["checksumsBytes"], row["checksumsSha256"], row["generatedAt"])
    require(data in (expected, expected.rstrip(b"\n")), "Noncanonical index")
    return row


def verified_payload(release, release_id, tag_sha, build, source, version, apk, sums, certificate, generated):
    require(certificate == SIGNER, "Official signer proof required")
    require(isinstance(apk, bytes) and isinstance(sums, bytes), "Exact local verified asset bytes required")
    proposed = canonical(build, source, version, len(apk), sha(apk), len(sums), sha(sums), generated)
    row = read_index(proposed)
    require(type(release_id) is int and release_id > 0 and release.get("id") == release_id, "Wrong release id")
    require(release.get("draft") is False and release.get("prerelease") is True, "Public Preview required")
    require(release.get("tag_name") == row["tag"] and release.get("target_commitish") == source and tag_sha == source, "Wrong tag/source")
    assets = release.get("assets")
    require(isinstance(assets, list) and len(assets) == 2, "Unique two release assets required")
    for prefix in ("apk", "checksums"):
        matches = [a for a in assets if isinstance(a, dict) and a.get("name") == row[prefix+"Name"]]
        require(len(matches) == 1, "Missing or duplicate release asset")
        a = matches[0]
        require(a.get("state") == "uploaded" and type(a.get("size")) is int and a["size"] == row[prefix+"Bytes"] and
            a.get("digest") == "sha256:" + row[prefix+"Sha256"] and a.get("browser_download_url") == row[prefix+"Url"], "Wrong published asset receipt")
    require(sums == (row["apkSha256"] + " "*2 + row["apkName"] + "\n").encode("ascii"), "Wrong canonical checksum line")
    return proposed


def transition(old, proposed, bootstrap=False):
    target = read_index(proposed)
    if old is None:
        require(bootstrap and (target["build"], target["source"], target["version"], target["apkBytes"], target["apkSha256"],
            target["checksumsBytes"], target["checksumsSha256"]) == BOOTSTRAP, "Initial index requires exact approved Normal1221")
        return True
    prior = read_index(old)
    require(not bootstrap, "Bootstrap may not overwrite an index")
    require(target["build"] >= prior["build"], "Index rollback refused")
    if target["build"] == prior["build"]:
        require(all(target[k] == prior[k] for k in KEYS if k != "generatedAt"), "Same-build identity changed")
        return False  # no refresh or rewrite
    require(target["generatedAt"] >= prior["generatedAt"], "Index time rollback refused")
    return True


def api(method, path, body=None):
    require(path.startswith(REPO + "/"), "Wrong repository")
    command = ["gh", "api", "--method", method, path]
    raw = None
    if body is not None:
        command += ["--input", "-"]
        raw = json.dumps(body, separators=(",", ":")).encode("ascii")
    outcome = subprocess.run(command, input=raw, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=30, check=False)
    require(outcome.returncode == 0 and len(outcome.stdout) <= 2*1024*1024, "Protected API operation failed")
    return json.loads(outcome.stdout)


def ref_tip(call):
    result = call("GET", REPO+"/git/ref/heads/preview-release-feed")
    obj = result.get("object", {})
    require(result.get("ref") == REF and obj.get("type") == "commit" and GIT_SHA.fullmatch(obj.get("sha", "")), "Exact existing feed ref required")
    return obj["sha"]


def tree_at(call, parent):
    commit = call("GET", REPO+"/git/commits/"+parent)
    tree = commit.get("tree", {}).get("sha", "")
    require(commit.get("sha") == parent and GIT_SHA.fullmatch(tree), "Invalid feed commit")
    result = call("GET", REPO+"/git/trees/"+tree)
    entries = result.get("tree")
    require(result.get("sha") == tree and result.get("truncated") is False and isinstance(entries, list) and len(entries) <= 1, "Unexpected feed tree")
    if not entries:
        return tree, None
    e = entries[0]
    require(e.get("path") == FILE and e.get("type") == "blob" and e.get("mode") == "100644" and GIT_SHA.fullmatch(e.get("sha", "")), "Unexpected feed path")
    blob = call("GET", REPO+"/git/blobs/"+e["sha"])
    require(blob.get("encoding") == "base64" and blob.get("sha") == e["sha"], "Wrong index blob")
    data = base64.b64decode("".join(blob["content"].splitlines()), validate=True)
    require(git_blob_sha(data) == e["sha"], "Index blob mismatch")
    return tree, data


def publish(call, expected_parent, payload, *, bootstrap=False, recheck=lambda: None):
    require(GIT_SHA.fullmatch(expected_parent), "Exact approved parent required")
    require(ref_tip(call) == expected_parent, "Feed parent changed")
    old_tree, old = tree_at(call, expected_parent)
    if not transition(old, payload, bootstrap):
        recheck()
        require(ref_tip(call) == expected_parent and tree_at(call, expected_parent)[1] == old, "Feed changed before unchanged receipt")
        return f"UNCHANGED {expected_parent} {sha(old)}"
    blob = call("POST", REPO+"/git/blobs", {"content":base64.b64encode(payload).decode("ascii"), "encoding":"base64"})
    require(blob.get("sha") == git_blob_sha(payload), "New index blob mismatch")
    tree = call("POST", REPO+"/git/trees", {"base_tree":old_tree, "tree":[{"path":FILE, "mode":"100644", "type":"blob", "sha":blob["sha"]}]})
    require(GIT_SHA.fullmatch(tree.get("sha", "")), "Invalid new tree")
    commit = call("POST", REPO+"/git/commits", {"message":"Publish verified Normal Preview index", "tree":tree["sha"], "parents":[expected_parent]})
    new = commit.get("sha", "")
    require(GIT_SHA.fullmatch(new) and new != expected_parent, "Invalid new commit")
    # Confirm the exact candidate is one file and same bytes before any ref mutation.
    candidate_tree, candidate_payload = tree_at(call, new)
    require(candidate_tree == tree["sha"] and candidate_payload == payload and
        [p.get("sha") for p in commit.get("parents", [])] == [expected_parent], "New commit content or parent mismatch")
    recheck()
    require(ref_tip(call) == expected_parent, "Feed changed before CAS")
    changed = call("PATCH", REPO+"/git/refs/heads/preview-release-feed", {"sha":new,"force":False})
    require(changed.get("ref") == REF and changed.get("object", {}).get("sha") == new, "Feed CAS unconfirmed")
    require(ref_tip(call) == new and tree_at(call, new)[1] == payload, "Feed readback mismatch")
    return f"COMMITTED {new} {sha(payload)}"


def require_absent_feed(call):
    # Matching references returns a list, and an empty result is required. A
    # transport error or a similarly named ref is NOT evidence of absence.
    require(call("GET", REPO+"/git/matching-refs/heads/preview-release-feed") == [], "Feed already exists or absence is unconfirmed")


def bootstrap_orphan(call, payload, *, recheck):
    transition(None, payload, bootstrap=True)
    require_absent_feed(call)
    blob = call("POST", REPO+"/git/blobs", {"content":base64.b64encode(payload).decode("ascii"), "encoding":"base64"})
    require(blob.get("sha") == git_blob_sha(payload), "Bootstrap blob mismatch")
    tree = call("POST", REPO+"/git/trees", {"tree":[{"path":FILE,"mode":"100644","type":"blob","sha":blob["sha"]}]})
    require(GIT_SHA.fullmatch(tree.get("sha", "")), "Invalid bootstrap tree")
    commit = call("POST", REPO+"/git/commits", {"message":"Initialize verified Normal Preview index", "tree":tree["sha"], "parents":[]})
    new = commit.get("sha", "")
    require(GIT_SHA.fullmatch(new), "Invalid bootstrap commit")
    actual = call("GET", REPO+"/git/commits/"+new)
    require(actual.get("sha") == new and actual.get("parents") == [] and commit.get("parents") == [], "Bootstrap commit must be orphan")
    require(tree_at(call,new) == (tree["sha"],payload), "Bootstrap candidate mismatch")
    recheck()
    require_absent_feed(call)
    # POST is create-if-absent. A race or ambiguous response fails closed; never
    # PATCH, force, delete, compensate or retry this one-time ref creation.
    created = call("POST", REPO+"/git/refs", {"ref":REF,"sha":new})
    require(created.get("ref") == REF and created.get("object",{}).get("type") == "commit" and created.get("object",{}).get("sha") == new, "Bootstrap ref creation unconfirmed")
    require(ref_tip(call) == new and tree_at(call,new)[1] == payload, "Bootstrap ref readback mismatch")
    return f"COMMITTED {new} {sha(payload)}"


def verify_public_readback(call, receipt, public_bytes):
    match = re.fullmatch(r"(COMMITTED|UNCHANGED) ([a-f0-9]{40}) ([a-f0-9]{64})", receipt)
    require(match is not None, "Invalid immutable index receipt")
    commit, digest = match[2], match[3]
    require(ref_tip(call) == commit, "Feed moved after publisher receipt")
    _, expected = tree_at(call, commit)  # Immutable commit, never mutable ref lookup.
    require(isinstance(expected, bytes) and sha(expected) == digest, "Immutable index payload digest mismatch")
    read_index(expected)
    require(isinstance(public_bytes, bytes) and len(public_bytes) <= 65536 and public_bytes == expected, "Public readback does not match exact index receipt")
    require(ref_tip(call) == commit, "Feed moved during public readback")


def confirm_readback():
    parser = argparse.ArgumentParser(description="Read-only exact public index confirmation")
    parser.add_argument("--receipt", required=True)
    parser.add_argument("--public-file", type=Path, required=True)
    parser.add_argument("--workflow-sha", required=True)
    args = parser.parse_args(sys.argv[2:])
    require(GIT_SHA.fullmatch(args.workflow_sha), "Exact reviewed workflow required")
    require(api("GET", REPO+"/git/ref/heads/main").get("object",{}).get("sha") == args.workflow_sha, "Protected main changed")
    path = args.public_file
    require(path.is_file() and not path.is_symlink() and 0 < path.stat().st_size <= 65536, "Invalid public readback file")
    verify_public_readback(api, args.receipt, path.read_bytes())
    print("PUBLIC_READBACK_CONFIRMED")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--release-id", type=int, required=True)
    parser.add_argument("--build", type=int, required=True)
    parser.add_argument("--source", required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--apk-sha", required=True)
    parser.add_argument("--certificate", required=True)
    parser.add_argument("--approved-parent")
    parser.add_argument("--bootstrap", action="store_true")
    parser.add_argument("--workflow-sha", required=True)
    args = parser.parse_args()
    if args.bootstrap:
        require(args.approved_parent is None and os.environ.get("VUELTY_BOOTSTRAP_APPROVED") == args.workflow_sha, "Separate exact bootstrap approval required")
        require(os.environ.get("GITHUB_REPOSITORY") == "alroy214/Vuelty" and os.environ.get("GITHUB_REF") == "refs/heads/main" and os.environ.get("GITHUB_EVENT_NAME") == "workflow_dispatch" and os.environ.get("GITHUB_RUN_ATTEMPT") == "1" and os.environ.get("GITHUB_ACTOR") == "alroy214" and os.environ.get("GITHUB_SHA") == args.workflow_sha == os.environ.get("GITHUB_WORKFLOW_SHA"), "Protected bootstrap workflow required")
        require((args.build,args.source,args.version) == BOOTSTRAP[:3], "Wrong bootstrap release pin")
    else:
        require(isinstance(args.approved_parent,str) and GIT_SHA.fullmatch(args.approved_parent), "Routine exact approved parent required")
    require(GIT_SHA.fullmatch(args.workflow_sha), "Exact reviewed workflow required")
    apk_name = f"Vuelty-Preview-v{args.version}-build-{args.build}.apk"
    require(VERSION.fullmatch(args.version) and 0 < args.build <= 999999999 and GIT_SHA.fullmatch(args.source), "Invalid exact release scope")
    apk_path, sums_path = Path("signed")/apk_name, Path("signed/SHA256SUMS.txt")
    for path, cap in ((apk_path,128*1024*1024),(sums_path,8192)):
        require(path.is_file() and not path.is_symlink() and 0 < path.stat().st_size <= cap, "Invalid local verified file")
    apk, sums = apk_path.read_bytes(), sums_path.read_bytes()
    require(sha(apk) == args.apk_sha, "Same-run APK digest mismatch")
    generated = int(time.time())
    def current_payload():
        require(api("GET", REPO+"/git/ref/heads/main").get("object",{}).get("sha") == args.workflow_sha, "Protected main changed")
        tag = api("GET", REPO+f"/git/ref/tags/main-preview-{args.build}")
        require(tag.get("object", {}).get("type") == "commit", "Unexpected tag type")
        # Existing protected publisher global canonical allocation precedes this helper. Recheck newest Normal tags.
        raw = subprocess.run(["gh","api","--paginate","--slurp",REPO+"/git/matching-refs/tags/main-preview-?per_page=100"], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=30, check=False)
        require(raw.returncode == 0 and len(raw.stdout) <= 2*1024*1024, "Newest release preflight unavailable")
        pages = json.loads(raw.stdout)
        require(isinstance(pages,list) and all(isinstance(p,list) for p in pages), "Invalid tag inventory")
        for entry in (e for p in pages for e in p):
            match = re.fullmatch(r"refs/tags/main-preview-([1-9][0-9]{0,8})", entry.get("ref", ""))
            require(not match or int(match[1]) <= args.build, "Newer Normal tag exists")
        release = api("GET", REPO+f"/releases/{args.release_id}")
        return verified_payload(release,args.release_id,tag["object"]["sha"],args.build,args.source,args.version,apk,sums,args.certificate,generated)
    payload = current_payload()
    def recheck():
        require(current_payload() == payload, "Release changed before index CAS")
    if args.bootstrap:
        print(bootstrap_orphan(api,payload,recheck=recheck))
    else:
        print(publish(api,args.approved_parent,payload,recheck=recheck))


if __name__ == "__main__":
    if sys.argv[1:2] == ["--confirm-readback"]:
        confirm_readback()
    else:
        main()
