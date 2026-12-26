import base64
import copy
import json
import unittest
from vuelty_normal_index_publisher import (BOOTSTRAP, FILE, GIT_SHA, KEYS, ORIGIN, REF, REPO, SIGNER,
    bootstrap_orphan, canonical, git_blob_sha, publish, read_index, sha, transition, verified_payload, verify_public_readback)

NOW = 1_800_000_000


def fixture(build=1222, generated=NOW):
    apk = b"synthetic APK bytes, no real signing"
    source, version = "a"*40, "0.3.0"
    name = f"Vuelty-Preview-v{version}-build-{build}.apk"
    sums = (sha(apk)+" "*2+name+"\n").encode("ascii")
    payload = canonical(build, source, version, len(apk), sha(apk), len(sums), sha(sums), generated)
    row = read_index(payload)
    assets = [{"state":"uploaded", "name":row[p+"Name"], "size":row[p+"Bytes"],
        "digest":"sha256:"+row[p+"Sha256"], "browser_download_url":row[p+"Url"]} for p in ("apk", "checksums")]
    release = {"id":7, "draft":False, "prerelease":True, "tag_name":row["tag"], "target_commitish":source, "assets":assets}
    return payload, release, apk, sums


class FakeApi:
    def __init__(self, old):
        self.parent = "1"*40
        self.tip = self.parent
        self.old_tree, self.new_tree, self.new = "2"*40, "3"*40, "4"*40
        self.blobs = {git_blob_sha(old):old}
        self.trees = {self.old_tree:git_blob_sha(old)}
        self.commits = {self.parent:self.old_tree}
        self.writes = []

    def __call__(self, method, path, body=None):
        if method == "GET" and path == REPO+"/git/ref/heads/preview-release-feed":
            return {"ref":REF,"object":{"type":"commit","sha":self.tip}}
        if method == "GET" and path.startswith(REPO+"/git/commits/"):
            s = path.rsplit("/",1)[1]
            return {"sha":s,"tree":{"sha":self.commits[s]}}
        if method == "GET" and path.startswith(REPO+"/git/trees/"):
            s = path.rsplit("/",1)[1]
            return {"sha":s,"truncated":False,"tree":[{"path":FILE,"mode":"100644","type":"blob","sha":self.trees[s]}]}
        if method == "GET" and path.startswith(REPO+"/git/blobs/"):
            s = path.rsplit("/",1)[1]
            return {"sha":s,"encoding":"base64","content":base64.b64encode(self.blobs[s]).decode("ascii")}
        self.writes.append((method,path,body))
        if method == "POST" and path == REPO+"/git/blobs":
            data = base64.b64decode(body["content"])
            s = git_blob_sha(data)
            self.blobs[s] = data
            return {"sha":s}
        if method == "POST" and path == REPO+"/git/trees":
            assert body["base_tree"] == self.old_tree and len(body["tree"]) == 1 and body["tree"][0]["path"] == FILE
            self.trees[self.new_tree] = body["tree"][0]["sha"]
            return {"sha":self.new_tree}
        if method == "POST" and path == REPO+"/git/commits":
            assert body["parents"] == [self.parent]
            self.commits[self.new] = body["tree"]
            return {"sha":self.new,"parents":[{"sha":self.parent}]}
        if method == "PATCH" and path == REPO+"/git/refs/heads/preview-release-feed":
            assert body == {"sha":self.new,"force":False} and self.tip == self.parent
            self.tip = self.new
            return {"ref":REF,"object":{"sha":self.new}}
        raise AssertionError("Unexpected operation")


class FakeBootstrapApi(FakeApi):
    def __init__(self):
        self.tip = None
        self.new_tree, self.new = "3"*40, "4"*40
        self.blobs, self.trees, self.commits, self.writes = {}, {}, {}, []
        self.collide = False
        self.wrong_parent = False

    def __call__(self, method, path, body=None):
        if method == "GET" and path == REPO+"/git/matching-refs/heads/preview-release-feed":
            return [] if self.tip is None else [{"ref":REF, "object":{"type":"commit","sha":self.tip}}]
        if method == "GET" and path.startswith(REPO+"/git/commits/"):
            result=super().__call__(method,path,body)
            result["parents"] = [{"sha":"9"*40}] if self.wrong_parent else []
            return result
        if method == "POST" and path == REPO+"/git/trees":
            self.writes.append((method,path,body))
            assert set(body) == {"tree"} and len(body["tree"]) == 1 and body["tree"][0]["path"] == FILE
            self.trees[self.new_tree] = body["tree"][0]["sha"]
            return {"sha":self.new_tree}
        if method == "POST" and path == REPO+"/git/commits":
            self.writes.append((method,path,body))
            assert body["parents"] == []
            self.commits[self.new] = body["tree"]
            return {"sha":self.new,"parents":[]}
        if method == "POST" and path == REPO+"/git/refs":
            self.writes.append((method,path,body))
            assert body == {"ref":REF,"sha":self.new}
            if self.collide:
                self.tip = "9"*40
                raise ValueError("Ref already exists")
            assert self.tip is None
            self.tip = self.new
            return {"ref":REF,"object":{"type":"commit","sha":self.new}}
        return super().__call__(method,path,body)


class PublisherGuards(unittest.TestCase):
    def test_orphan_bootstrap_is_exact_single_atomic_create_and_readback(self):
        payload = canonical(*BOOTSTRAP, NOW)
        api = FakeBootstrapApi()
        receipt = bootstrap_orphan(api, payload, recheck=lambda:None)
        self.assertEqual(receipt, f"COMMITTED {api.new} {sha(payload)}")
        self.assertEqual([p for _,p,_ in api.writes], [REPO+"/git/blobs",REPO+"/git/trees",REPO+"/git/commits",REPO+"/git/refs"])
        verify_public_readback(api, receipt, payload)
        writes = list(api.writes)
        with self.assertRaises(ValueError): bootstrap_orphan(api, payload, recheck=lambda:None)
        self.assertEqual(api.writes,writes)
        api.tip = "9"*40
        with self.assertRaises(ValueError): verify_public_readback(api, receipt, payload)
        self.assertEqual(api.writes,writes)

    def test_orphan_bootstrap_rejects_wrong_identity_parent_and_races(self):
        payload = canonical(*BOOTSTRAP, NOW)
        api = FakeBootstrapApi()
        with self.assertRaises(ValueError): bootstrap_orphan(api, fixture()[0], recheck=lambda:None)
        self.assertEqual(api.writes,[])
        api.wrong_parent = True
        with self.assertRaises(ValueError): bootstrap_orphan(api,payload,recheck=lambda:None)
        self.assertEqual(len(api.writes),3)
        moved = FakeBootstrapApi()
        def compete(): moved.tip = "9"*40
        with self.assertRaises(ValueError): bootstrap_orphan(moved,payload,recheck=compete)
        self.assertEqual(len(moved.writes),3)
        raced = FakeBootstrapApi()
        raced.collide=True
        with self.assertRaises(ValueError): bootstrap_orphan(raced,payload,recheck=lambda:None)
        self.assertEqual(len(raced.writes),4)
        self.assertTrue(all(method == "POST" for method,_,_ in raced.writes))
        self.assertEqual(raced.tip,"9"*40)
        denied = FakeBootstrapApi()
        def no_preflight(method,path,body=None):
            if path.endswith("/git/matching-refs/heads/preview-release-feed"):
                raise ValueError("Unavailable")
            return denied(method,path,body)
        with self.assertRaises(ValueError): bootstrap_orphan(no_preflight,payload,recheck=lambda:None)
        self.assertEqual(denied.writes,[])

    def test_real_bootstrap_receipt_is_exact_and_not_routine_write(self):
        payload = canonical(*BOOTSTRAP, NOW)
        row = read_index(payload)
        self.assertEqual(row["versionCode"],1224)
        self.assertEqual(row["checksumsBytes"],103)
        self.assertEqual(sha((row["apkSha256"]+" "*2+row["apkName"]+"\n").encode("ascii")),row["checksumsSha256"])
        self.assertTrue(transition(None,payload,bootstrap=True))
        with self.assertRaises(ValueError): transition(None,payload)
        with self.assertRaises(ValueError): transition(None,fixture()[0],bootstrap=True)
        with self.assertRaises(ValueError): transition(payload,payload,bootstrap=True)

    def test_exact_public_receipt_and_checksum_bytes(self):
        payload, release, apk, sums = fixture()
        def derive(r=release, a=apk, s=sums, cert=SIGNER):
            return verified_payload(r,7,"a"*40,1222,"a"*40,"0.3.0",a,s,cert,NOW)
        self.assertEqual(derive(),payload)
        for key,value in (("draft",True),("prerelease",False),("target_commitish","e"*40),("tag_name","main-preview-ai-1222"),("id",8)):
            bad=copy.deepcopy(release); bad[key]=value
            with self.assertRaises(ValueError): derive(bad)
        for key,value in (("digest","sha256:"+"f"*64),("state","new"),("size",1),("browser_download_url","https://example.invalid/a")):
            bad=copy.deepcopy(release); bad["assets"][0][key]=value
            with self.assertRaises(ValueError): derive(bad)
        with self.assertRaises(ValueError): derive(a=b"wrong")
        with self.assertRaises(ValueError): derive(s=sums.replace(b"  ",b" "))
        with self.assertRaises(ValueError): derive(cert="f"*64)

    def test_canonical_and_monotonic_no_overwrite(self):
        old=fixture(1222)[0]
        self.assertFalse(transition(old,fixture(1222,NOW+100)[0]))
        self.assertTrue(transition(old,fixture(1223)[0]))
        for target in (fixture(1221)[0],fixture(1223,NOW-1)[0],old.replace(b'"version":"0.3.0"',b'"version":"0.3.1"'),old.replace(b'"schema":1',b'"schema":1,"schema":1')):
            with self.assertRaises(ValueError): transition(old,target)

    def test_only_fast_forward_exact_file_and_no_duplicate(self):
        old=fixture(1222)[0]; new=fixture(1223)[0]
        same=FakeApi(old)
        self.assertEqual(publish(same,same.parent,fixture(1222,NOW+100)[0]),f"UNCHANGED {same.parent} {sha(old)}")
        self.assertEqual(same.writes,[])
        api=FakeApi(old)
        self.assertEqual(publish(api,api.parent,new),f"COMMITTED {api.new} {sha(new)}")
        self.assertEqual(len(api.writes),4)
        self.assertEqual(api.writes[-1],("PATCH",REPO+"/git/refs/heads/preview-release-feed",{"sha":api.new,"force":False}))
        conflict=FakeApi(old)
        def move(): conflict.tip="9"*40
        with self.assertRaises(ValueError): publish(conflict,conflict.parent,new,recheck=move)
        self.assertEqual([x[0] for x in conflict.writes],["POST","POST","POST"])


    def test_public_readback_cannot_adopt_competing_ref_after_receipt(self):
        old=fixture(1222)[0]; new=fixture(1223)[0]; unrelated=fixture(1224)[0]
        api=FakeApi(old)
        receipt=publish(api,api.parent,new)
        verify_public_readback(api,receipt,new)
        writes=list(api.writes)
        for bad_receipt,bad_bytes in ((receipt,unrelated),(receipt+"\nextra",new),
                (f"COMMITTED {api.new} {sha(unrelated)}", unrelated)):
            with self.assertRaises(ValueError): verify_public_readback(api,bad_receipt,bad_bytes)
        # Another valid-looking index has moved the live ref; matching CDN and mutable ref must not pass.
        other_commit,other_tree="8"*40,"7"*40
        other_blob=git_blob_sha(unrelated)
        api.blobs[other_blob]=unrelated
        api.trees[other_tree]=other_blob
        api.commits[other_commit]=other_tree
        api.tip=other_commit
        with self.assertRaises(ValueError): verify_public_readback(api,receipt,unrelated)
        self.assertEqual(api.writes,writes)
        # Even if public bytes still match the original receipt, reject a move during immutable readback.
        api.tip=api.new
        def move_during_read(method,path,body=None):
            result=api(method,path,body)
            if path == REPO+"/git/blobs/"+git_blob_sha(new): api.tip=other_commit
            return result
        with self.assertRaises(ValueError): verify_public_readback(move_during_read,receipt,new)
        self.assertEqual(api.writes,writes)


if __name__ == "__main__":
    unittest.main()
