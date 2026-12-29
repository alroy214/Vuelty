#!/usr/bin/env python3
"""Unsigned packaging evidence only. No external I/O. HOLD unreviewed authority changes."""
from collections import Counter
from pathlib import Path
import difflib
import hashlib
import json
import re
import sys
import xml.etree.ElementTree as ET
import zipfile

if sys.flags.optimize:
    raise SystemExit("Optimized Python is forbidden for evidence validation")

ANDROID = "{http://schemas.android.com/apk/res/android}"
ENGINE = "com.vuelty.travel.engine.preview.permission.BIND_ENGINE"
HOSTS = ("en.wikivoyage.org", "api.github.com", "github.com", "release-assets.githubusercontent.com",
         "huggingface.co", "us.aws.cdn.hf.co")
GOOGLE = ("www.googleapis.com", "sheets.googleapis.com")
POLICY = {"off":"preview_guide_network", "on":"preview_guide_google_drive_network"}
COMPONENTS = {"activity","activity-alias","service","receiver","provider"}

def shape(node):
    return (node.tag, tuple(sorted(node.attrib.items())), (node.text or "").strip(),
            tuple(sorted((shape(c) for c in node), key=repr)))

def permissions(doc):
    return Counter(shape(n) for n in doc if n.tag.startswith("uses-permission") or n.tag in
        {"permission","permission-group","permission-tree"})

def network(root, enabled):
    assert root.tag == "network-security-config" and not root.attrib
    assert [c.tag for c in root] == ["base-config","domain-config"]
    base, domain = list(root)
    assert base.attrib == domain.attrib == {"cleartextTrafficPermitted":"false"}
    assert len(base) == 1 and base[0].tag == "trust-anchors" and not base[0].attrib and len(base[0]) == 0
    domains = list(domain.findall("domain"))
    expected = HOSTS + (GOOGLE if enabled else ())
    assert tuple(n.text.strip() for n in domains) == expected
    assert all(n.attrib == {"includeSubdomains":"false"} and len(n)==0 for n in domains)
    assert len(domain) == len(domains)+1
    anchors=domain.find("trust-anchors")
    assert anchors is not None and not anchors.attrib and len(anchors)==1
    assert anchors[0].tag == "certificates" and anchors[0].attrib == {"src":"system"} and len(anchors[0])==0

def verify_identity(doc, policy, textual):
    assert doc.tag == "manifest" and doc.get("package") == "com.vuelty.travel.preview"
    assert doc.get(ANDROID+"versionCode") == "10004" and doc.get(ANDROID+"versionName") == "0.3.0-preview"
    assert [n.get(ANDROID+"name") for n in doc if n.tag.startswith("uses-permission")].count(ENGINE)==1
    app = doc.find("application")
    assert app is not None and app.get(ANDROID+"allowBackup") == "false"
    if textual:
        assert app.get(ANDROID+"networkSecurityConfig") == "@xml/"+policy
    else:
        assert app.get(ANDROID+"networkSecurityConfig"), "Missing compiled network security reference"

def resolve_policy(tree, table, policy):
    # aapt dump --values resources prints one exact row per resource configuration,
    # immediately followed by its typed value. Reject aliases/overrides/ambiguity.
    assert policy in POLICY.values()
    references=re.findall(r'android:networkSecurityConfig\([^)]*\)=@0x([0-9a-fA-F]{8})(?![0-9a-fA-F])',tree)
    assert len(references)==1, "Missing/ambiguous compiled network reference"
    rid=references[0]
    qualified="com.vuelty.travel.preview:xml/"+policy
    spec=re.compile(r'\s*spec resource 0x'+re.escape(rid)+r'\s+'+re.escape(qualified)+r':.*')
    rows=table.splitlines()
    spec_rows=[line for line in rows if re.match(r'\s*spec resource 0x'+re.escape(rid)+r'\b',line)]
    assert len(spec_rows)==1 and spec.fullmatch(spec_rows[0]), "Compiled resource name mismatch or ambiguity"
    indexes=[i for i,line in enumerate(rows) if re.match(r'\s*resource 0x'+re.escape(rid)+r'\b',line)]
    assert len(indexes)==1, "Missing/overridden compiled policy resource"
    i=indexes[0]; assert i+1<len(rows)
    configs=[line for line in rows[:i] if re.match(r"\s*config\s",line)]
    assert configs and re.fullmatch(r"\s*config \(default\)(?: flags=0x[0-9a-fA-F]+(?: \[(?:sparse|offset16)\])*)?:\s*",configs[-1]), "Policy must be the default configuration"
    assert re.fullmatch(r'\s*resource 0x'+re.escape(rid)+r'\s+'+re.escape(qualified)+r':\s+t=0x03\b.*',rows[i]), "Policy is not an exact file resource"
    value=re.fullmatch(r'\s*\(string(?:8|16)\) "(res/[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*\.xml)"\s*',rows[i+1])
    assert value is not None, "Compiled policy archive path missing or invalid"
    archive_path=value.group(1)
    assert all(part not in (".","..") for part in archive_path.split("/"))
    return rid,archive_path

def inspect(apk, output, tree, table, policy):
    apk,output,tree,table = map(Path,(apk,output,tree,table))
    assert policy in POLICY.values()
    rid, archive_path = resolve_policy(tree.read_text(), table.read_text(), policy)
    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
        assert len(names)==len(set(names))
        assert archive_path in names
        assert not any(x.lower().endswith((".litertlm",".tflite",".gguf",".safetensors","/liblitertlm_jni.so")) for x in names)
        assert not any(x.upper().startswith("META-INF/") and x.upper().endswith((".RSA",".DSA",".EC",".SF")) for x in names)
    for filename in ("merged-manifest.xml","packaged-manifest.xml","apk-manifest.xml"):
        verify_identity(ET.parse(output/filename).getroot(),policy,filename!="apk-manifest.xml")
    network(ET.parse(output/"apk-network.xml").getroot(),policy==POLICY["on"])
    with apk.open("rb") as f:
        digest=hashlib.file_digest(f,"sha256").hexdigest()
    (output/"apk-evidence.json").write_text(json.dumps({"bytes":apk.stat().st_size,"sha256":digest,"policy":policy,
        "unsigned":True,"networkResourceId":"0x"+rid,"networkArchivePath":archive_path},indent=2)+"\n")

def authority_parts(doc):
    app=doc.find("application")
    assert app is not None
    # Preserve every attribute and nested element. Only the already verified exact TLS resource
    # reference is normalized, as its numeric ID can legitimately differ between APKs.
    app.attrib.pop(ANDROID+"networkSecurityConfig",None)
    return {
        "manifest-root": (doc.tag,tuple(sorted(doc.attrib.items()))),
        "permissions": sorted(permissions(doc).items(),key=repr),
        "root-other": sorted((shape(n) for n in doc if n.tag!="application" and
            not n.tag.startswith("uses-permission") and n.tag not in {"permission","permission-group","permission-tree"}),key=repr),
        "application-attrs": tuple(sorted(app.attrib.items())),
        "components": sorted((shape(n) for n in app if n.tag in COMPONENTS),key=repr),
        "application-other": sorted((shape(n) for n in app if n.tag not in COMPONENTS),key=repr),
    }

def compare(output):
    output=Path(output)
    holds=[]
    offdeps=(output/"off/dependencies.txt").read_text().splitlines()
    ondeps=(output/"on/dependencies.txt").read_text().splitlines()
    (output/"dependencies.diff").write_text("\n".join(difflib.unified_diff(offdeps,ondeps,fromfile="off",tofile="on"))+"\n")
    assert offdeps and ondeps, "Missing dependency report"
    assert not any(re.search(r"\b(?:FAILED|UNRESOLVED|Could not resolve|Could not find)\b", line, re.I)
                   for line in offdeps + ondeps), "Unresolved dependency graph"
    assert not any("com.google.android.gms:play-services-auth:" in line for line in offdeps)
    assert any(re.search(r'com\.google\.android\.gms:play-services-auth:22\.0\.0(?:\s|$)',line)
               and " -> " not in line for line in ondeps), "Pinned opt-in dependency not proved"
    for manifest in ("merged-manifest.xml","packaged-manifest.xml","apk-manifest.xml"):
        off,on=(ET.parse(output/mode/manifest).getroot() for mode in ("off","on"))
        p0,p1=permissions(off),permissions(on)
        if p0!=p1:
            holds.append(manifest+":PERMISSION_DELTA")
            (output/(manifest+".permissions.json")).write_text(json.dumps(
                {"removed":list((p0-p1).items()),"added":list((p1-p0).items())},indent=2)+"\n")
        a,b=authority_parts(off),authority_parts(on)
        changed=[key for key in a if a[key]!=b[key]]
        (output/(manifest+".authority.json")).write_text(json.dumps(
            {"changed":changed, "off":{k:a[k] for k in changed},"on":{k:b[k] for k in changed}},indent=2)+"\n")
        holds.extend(manifest+":"+key.upper() for key in changed if key!="permissions")
    if offdeps != ondeps: holds.append("DEPENDENCY_DELTA_REQUIRES_REVIEW")
    summary={"comparison":"unsigned Normal OFF/ON only","holds":holds,
             "dependencies":"review exact dependency diff; never authorization","activationAllowed":False}
    (output/"result.json").write_text(json.dumps(summary,indent=2)+"\n")
    print("UNSIGNED NORMAL PAIR: "+("HOLD — review exact manifest evidence" if holds else "No manifest authority delta; dependency review still required"))
    for hold in holds: print("HOLD "+hold)
    if holds: raise SystemExit(1)

if __name__ == "__main__":
    if sys.argv[1]=="resolve" and len(sys.argv)==5:
        print(resolve_policy(Path(sys.argv[2]).read_text(),Path(sys.argv[3]).read_text(),sys.argv[4])[1])
    elif sys.argv[1]=="inspect" and len(sys.argv)==7: inspect(*sys.argv[2:])
    elif sys.argv[1]=="compare" and len(sys.argv)==3: compare(sys.argv[2])
    else: raise SystemExit("Invalid fixed command")
