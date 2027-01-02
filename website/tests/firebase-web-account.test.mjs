import test from "node:test";
import assert from "node:assert/strict";
import {ACCOUNT_APP_NAME,CANONICAL_ORIGIN,VUELTY_CONFIG,exactAccountApp} from "../public/vuelty-account-config.mjs";
import {createFirebaseWebAccount} from "../public/firebase-web-account.mjs";
const tick=()=>new Promise(resolve=>setImmediate(resolve));
function fixture(){
 let notify, fail, popupResolve, logoutResolve, calls=0, logoutCalls=0;
 const auth={app:{name:ACCOUNT_APP_NAME,options:{...VUELTY_CONFIG}},currentUser:null};
 class GoogleAuthProvider { setCustomParameters(x){assert.deepEqual(x,{prompt:"select_account"});} }
 const sdk={GoogleAuthProvider,onAuthStateChanged(a,next,error){assert.equal(a,auth);notify=next;fail=error;return()=>{};},
   signInWithPopup(a,p){assert.equal(a,auth);assert(p instanceof GoogleAuthProvider);calls++;return new Promise(r=>popupResolve=r);},
   signOut(a){assert.equal(a,auth);logoutCalls++;return new Promise(r=>logoutResolve=r);}};
 function user(uid,over={}){return {uid,emailVerified:true,email:"fixture@example.invalid",async getIdTokenResult(){
   return {claims:{aud:VUELTY_CONFIG.projectId,iss:"https://securetoken.google.com/"+VUELTY_CONFIG.projectId,sub:uid,
     firebase:{sign_in_provider:"google.com"},...over}};}}}
 return {auth,sdk,user,emit:u=>{auth.currentUser=u;notify(u);},late:u=>notify(u),
  fail:()=>fail(),resolve:u=>{auth.currentUser=u;popupResolve({user:u});notify(u);},
  clear:()=>{auth.currentUser=null;logoutResolve();notify(null);},
  count:()=>calls,logoutCalls:()=>logoutCalls};
}
test("fixed origin and project including shared Hosting project denial; no popup on startup",async()=>{
 const f=fixture();assert(exactAccountApp(CANONICAL_ORIGIN,f.auth.app));
 assert(!exactAccountApp("https://other.invalid",f.auth.app));
 assert(!exactAccountApp(CANONICAL_ORIGIN,{...f.auth.app,options:{...VUELTY_CONFIG,projectId:"pointify-community-preview"}}));
 const s=createFirebaseWebAccount({origin:CANONICAL_ORIGIN,...f});f.emit(null);await tick();
 assert.equal(f.count(),0);assert.equal(s.ownerLease(),null);
});
test("one explicit Google popup, sign out invalidates lease before SDK clear, old event cannot restore",async()=>{
 const f=fixture(),s=createFirebaseWebAccount({origin:CANONICAL_ORIGIN,...f});f.emit(null);await tick();
 const pending=s.signIn();assert.equal(await s.signIn(),false);assert.equal(f.count(),1);
 const u=f.user("owner");f.resolve(u);assert(await pending);const old=s.ownerLease();assert(s.owns(old));
 const clear=s.signOut();assert.equal(f.logoutCalls(),1);assert.equal(s.ownerLease(),null);assert(!s.owns(old));
 f.late(u);f.clear();assert(await clear);assert(!s.owns(old));assert.equal(s.ownerLease(),null);
 f.late(u);await tick();assert.equal(s.ownerLease(),null);
});
test("wrong provider or token project never obtains a lease",async()=>{
 for(const over of [{aud:"other"},{firebase:{sign_in_provider:"password"}},{sub:"other"}]){
  const f=fixture(),s=createFirebaseWebAccount({origin:CANONICAL_ORIGIN,...f});f.emit(null);await tick();
  const pending=s.signIn();f.resolve(f.user("owner",over));assert.equal(await pending,false);assert.equal(s.ownerLease(),null);
 }
});
test("observer account switch and stale async proof cannot restore old owner",async()=>{
 const f=fixture(),s=createFirebaseWebAccount({origin:CANONICAL_ORIGIN,...f});
 let finish;const a=f.user("owner");a.getIdTokenResult=()=>new Promise(r=>finish=r);f.emit(a);
 const b=f.user("other");f.emit(b);await tick();const lease=s.ownerLease();assert.equal(lease.uid,"other");
 finish({claims:{aud:VUELTY_CONFIG.projectId,iss:"https://securetoken.google.com/"+VUELTY_CONFIG.projectId,sub:"owner",firebase:{sign_in_provider:"google.com"}}});
 await tick();assert(s.owns(lease));f.emit(null);assert.equal(s.ownerLease(),null);
});
test("sign-out failure holds; no second popup until explicit clear succeeds",async()=>{
 const f=fixture();f.sdk.signOut=()=>Promise.reject(Error("fixture"));const s=createFirebaseWebAccount({origin:CANONICAL_ORIGIN,...f});
 f.emit(f.user("owner"));await tick();assert(s.ownerLease());assert.equal(await s.signOut(),false);
 assert.equal(s.ownerLease(),null);assert.equal(await s.signIn(),false);
});

test("same UID replacement invalidates the old lease before observer delivery",async()=>{
 const f=fixture(),s=createFirebaseWebAccount({origin:CANONICAL_ORIGIN,...f});
 f.emit(f.user("owner"));await tick();const previous=s.ownerLease();assert(previous);
 const next=f.user("owner");f.auth.currentUser=next;
 assert.equal(s.ownerLease(),null);assert(!s.owns(previous));
 f.late(next);await tick();assert(s.ownerLease());assert(!s.owns(previous));
});
