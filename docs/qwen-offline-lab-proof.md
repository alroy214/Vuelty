# Optional Qwen physical-device proof

This is a lab acceptance check, not Qwen support in the normal Ask panel.
It uses the exact pinned Qwen INT4 no-think asset, the app's existing LiteRT-LM
0.16.1 Android CPU runtime, the model's 1,280-token context ceiling and a
16-token output cap. It submits only a fixed short diagnostic prompt, with
tool calling disabled. No itinerary, user query, account or network is used.

1. Use the same ARM64 lab app installation and signature throughout. From
   the lab Ask panel, explicitly download the Qwen file and wait for the
   verified/saved label. Do not clear app data or uninstall.
2. Enable airplane mode, turn off Wi-Fi and Bluetooth tethering, and remove
   Ethernet/USB tethering. Connect over USB ADB only, and leave all network
   transports disconnected until the proof ends. Airplane mode by itself
   is not sufficient; Android can keep Wi-Fi on.
3. Run only the real smoke on that device:

       cd android
       gradle --no-daemon -PvueltyModelRuntime=lab -Pandroid.testInstrumentationRunnerArguments.class=com.vuelty.travel.QwenRealArm64SmokeTest -Pandroid.testInstrumentationRunnerArguments.vueltyQwenRealSmoke=true :app:connectedDebugAndroidTest

Without the explicit test argument the smoke is skipped, not passed. With it,
the test fails if an ARM64 device or the stored model is missing, if the model
does not re-verify, or if the native response does not match the diagnostic.
The test checks airplane mode, no default network and no visible
Internet-capable network immediately before and after inference. These are
snapshots; keep the radios and network accessories disconnected throughout.
The connectivity query temporarily adopts the shell's network-state permission
inside the instrumentation process; it adds no app manifest permission.
A pass proves one live offline prompt on that device, not general Ask support,
language quality, production release, or online search.

Reference: [pinned LiteRT-LM 0.16.1 API](https://github.com/google-ai-edge/LiteRT-LM/blob/v0.16.1/kotlin/java/com/google/ai/edge/litertlm/Config.kt)
and [model publisher specifications](https://huggingface.co/litert-community/Qwen3-0.6B-int4).

## Connected Android: prove the download button first

Run on a dedicated, authorized ARM64 lab installation without a saved Qwen file.
This explicitly requests one real transfer of exactly 347,251,840 bytes
from the pinned official release. Use an unmetered connection. Do not clear
or uninstall any existing installation to meet this condition. This validation
has no fake transport and does not run in ordinary CI.

    cd android
    gradle --no-daemon -PvueltyModelRuntime=lab -Pandroid.testInstrumentationRunnerArguments.class=com.vuelty.travel.QwenRealAndroidDownloadTest -Pandroid.testInstrumentationRunnerArguments.vueltyQwenRealDownload=true :app:connectedDebugAndroidTest

The test mounts the same Ask model entry used by the app, taps its real Download
button, and requires the verified-saved UI and a fresh exact size/SHA check of
the app-private file. A successful test leaves the verified file installed for
the separate offline smoke above, rather than downloading it twice. Without
the explicit test argument, the test is skipped and transfers nothing.
