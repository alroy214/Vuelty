import {ACCOUNT_APP_NAME, CANONICAL_ORIGIN, VUELTY_CONFIG, exactAccountApp} from "./vuelty-account-config.mjs";
import {createFirebaseWebAccount} from "./firebase-web-account.mjs";

const status = document.getElementById("account-status");
const login = document.getElementById("account-sign-in");
const logout = document.getElementById("account-sign-out");
function unavailable() {
  status.textContent = "Account sign-in is unavailable right now. Local and offline use are unaffected.";
  login.hidden = true; logout.hidden = true;
}
async function mount() {
  if (!status || !login || !logout || location.origin !== CANONICAL_ORIGIN) return;
  try {
    // Pinned official Firebase modular SDK. Never consume shared Hosting /__/firebase/init.json.
    const {initializeApp} = await import("https://www.gstatic.com/firebasejs/13.5.1/firebase-app.js");
    const sdk = await import("https://www.gstatic.com/firebasejs/13.5.1/firebase-auth.js");
    const app = initializeApp(VUELTY_CONFIG, ACCOUNT_APP_NAME);
    if (!exactAccountApp(location.origin, app)) { unavailable(); return; }
    const auth = sdk.initializeAuth(app, {
      persistence: sdk.browserSessionPersistence,
      popupRedirectResolver: sdk.browserPopupRedirectResolver
    });
    const account = createFirebaseWebAccount({origin:location.origin, auth, sdk});
    account.subscribe(({phase,label,message}) => {
      const fallback = {
        checking:"Checking account…",guest:"You are not signed in.",
        "signing-in":"Waiting for Google sign-in…","signed-in":label ? "Signed in as " + label : "Signed in.",
        clearing:"Signing out…",blocked:"Account unavailable. Sign out before trying again.",
        unavailable:"Account sign-in unavailable."
      };
      status.textContent = message || fallback[phase];
      login.hidden = phase !== "guest"; login.disabled = phase !== "guest";
      logout.hidden = phase !== "signed-in" && phase !== "blocked";
      logout.disabled = logout.hidden;
    });
    login.addEventListener("click", () => { void account.signIn(); });
    logout.addEventListener("click", () => { void account.signOut(); });
    // Do not dispose on pagehide: bfcache restoration keeps the same document/observer.
  } catch { unavailable(); }
}
void mount();
