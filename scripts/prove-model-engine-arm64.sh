#!/usr/bin/env bash
# CI-only packaging proof. Does not execute native code, use a release signer,
# modify the Vuelty application, or publish an APK.
set -euo pipefail
work="$1"
mode="${MODE:?set MODE}"
expected=371cdedd8a3b24cfb81a21c0a760b89bc3e3d22e03e7402c518e4d8fe1d1402e
app_id=com.vuelty.travel.engineproof
native_name=lib/arm64-v8a/liblitertlm_jni.so

if [[ "$mode" == build ]]; then
  mkdir -p "$work/src/main" "$work/src/androidTest/java/com/vuelty/travel/engineproof"
  cat > "$work/settings.gradle.kts" <<'EOF'
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositories { google(); mavenCentral() }
}
rootProject.name = "VueltyEnginePackagingProof"
EOF
  cat > "$work/build.gradle.kts" <<'EOF'
plugins { id("com.android.application") version "8.11.1" }
android {
    namespace = "com.vuelty.travel.engineproof"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.vuelty.travel.engineproof"
        minSdk = 26
        targetSdk = 35
        testInstrumentationRunner = "com.vuelty.travel.engineproof.VerifyEngineBytes"
        ndk { abiFilters.add("arm64-v8a") }
    }
    packaging.jniLibs.useLegacyPackaging = true
}
dependencies {
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.16.1")
}
EOF
  cat > "$work/src/main/AndroidManifest.xml" <<'EOF'
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:allowBackup="false" android:label="Vuelty Engine Packaging Proof"
        android:supportsRtl="true" />
</manifest>
EOF
  cat > "$work/src/androidTest/java/com/vuelty/travel/engineproof/VerifyEngineBytes.java" <<'EOF'
package com.vuelty.travel.engineproof;
import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import java.io.File;
import java.io.FileInputStream;
import java.security.MessageDigest;
import java.util.Locale;

public final class VerifyEngineBytes extends Instrumentation {
    public void onCreate(Bundle args) { super.onCreate(args); start(); }
    public void onStart() {
        Bundle result = new Bundle();
        try {
            File engine = new File(getTargetContext().getApplicationInfo().nativeLibraryDir, "liblitertlm_jni.so");
            if (engine.length() != 21529648L) throw new IllegalStateException("Incorrect native size");
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            try (FileInputStream source = new FileInputStream(engine)) {
                byte[] buffer = new byte[65536];
                int size;
                while ((size = source.read(buffer)) != -1) sha.update(buffer, 0, size);
            }
            StringBuilder digest = new StringBuilder();
            for (byte value : sha.digest()) digest.append(String.format(Locale.ROOT, "%02x", value & 255));
            String expected = "371cdedd8a3b24cfb81a21c0a760b89bc3e3d22e03e7402c518e4d8fe1d1402e";
            if (!expected.equals(digest.toString())) throw new IllegalStateException("Native SHA-256 differs");
            result.putString("engine_sha256", digest.toString());
            finish(Activity.RESULT_OK, result);
        } catch (Exception e) {
            result.putString("engine_proof_error", e.toString());
            finish(Activity.RESULT_CANCELED, result);
        }
    }
}
EOF
  gradle --no-daemon -p "$work" assembleDebug assembleDebugAndroidTest
  apk="$work/build/outputs/apk/debug/VueltyEnginePackagingProof-debug.apk"
  test -f "$apk"
  aapt="$(find "$ANDROID_HOME/build-tools" -name aapt -type f | sort -V | tail -1)"
  "${aapt%/*}/apksigner" verify "$apk"
  "$aapt" dump badging "$apk" | sed -n '1p' | grep -F "name='$app_id'"
  APK="$apk" EXPECTED="$expected" NATIVE_NAME="$native_name" python3 - <<'PY'
import hashlib
import os
import zipfile
path = os.environ["APK"]
with zipfile.ZipFile(path) as apk:
    libs = [name for name in apk.namelist() if name.startswith("lib/")]
    assert libs and all(name.startswith("lib/arm64-v8a/") for name in libs), libs
    entry = apk.getinfo(os.environ["NATIVE_NAME"])
    assert entry.compress_type == zipfile.ZIP_DEFLATED, entry.compress_type
    blob = apk.read(entry)
    assert len(blob) == 21529648, len(blob)
    assert hashlib.sha256(blob).hexdigest() == os.environ["EXPECTED"]
    assert not any(name.endswith((".litertlm", ".gguf", ".tflite", ".safetensors")) for name in apk.namelist())
    print(f"ARM64 proof APK: {os.path.getsize(path)} bytes")
    print(f"JNI: {entry.compress_size} compressed bytes, {len(blob)} unpacked bytes, exact SHA-256")
PY
elif [[ "$mode" == install ]]; then
  abi="$(adb shell getprop ro.product.cpu.abilist | tr -d '\r')"
  if [[ ",$abi," != *,arm64-v8a,* ]]; then
    echo "::notice::This stock emulator exposes $abi; ARM64 installation was not attempted."
    exit 0
  fi
  apk="$work/build/outputs/apk/debug/VueltyEnginePackagingProof-debug.apk"
  test_apk="$work/build/outputs/apk/androidTest/debug/VueltyEnginePackagingProof-debug-androidTest.apk"
  adb install "$apk"
  adb install "$test_apk"
  result="$(adb shell am instrument -w "$app_id.test/$app_id.VerifyEngineBytes")"
  printf '%s\n' "$result"
  grep -F "engine_sha256=$expected" <<< "$result"
  grep -F 'INSTRUMENTATION_CODE: -1' <<< "$result"
else
  echo "Use MODE=build or MODE=install" >&2
  exit 2
fi
