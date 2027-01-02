// Exact public Web Firebase client config, dedicated Vuelty project. No Admin credential.
export const CANONICAL_ORIGIN = "https://vuelty.web.app";
export const ACCOUNT_APP_NAME = "vuelty-account";
export const VUELTY_CONFIG = Object.freeze({
  apiKey: "AIzaSyCRGr6w-3jCHjH3vGlnu-JSnHoyJ-SsKSw",
  authDomain: "vuelty-81a52.firebaseapp.com",
  projectId: "vuelty-81a52",
  messagingSenderId: "303301780465",
  appId: "1:303301780465:web:c4b1157fc6f355e9349a50"
});
export function exactAccountApp(origin, app) {
  return origin === CANONICAL_ORIGIN && app?.name === ACCOUNT_APP_NAME &&
    Object.entries(VUELTY_CONFIG).every(([key, value]) => app.options?.[key] === value);
}
