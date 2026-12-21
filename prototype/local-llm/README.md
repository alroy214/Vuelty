# Vuelty local model prototype

Standalone test app; not linked to the Vuelty app or release build. LiteRT-LM
0.16.1 requires newer Kotlin metadata support than Vuelty's Kotlin 2.0.21,
so this lab pins its own build tools. CPU only; targets ARM64 devices.
No account, API key or access to saved trips. Online search defaults off.
When enabled, the local model decides whether it needs Wikivoyage sources.
Only the separately entered public destination is sent over HTTPS. The
question and model execution stay on the device.

Build with JDK 17, Gradle 8.13 and Android SDK 36:
`gradle -p prototype/local-llm testDebugUnitTest assembleDebug`.
Unit tests use tiny in-memory fixtures; no production data or model downloads.

In a browser, open the official
[LiteRT Community Gemma 3 1B repository](https://huggingface.co/litert-community/Gemma3-1B-IT),
review its terms and choose the Gemma 3 1B INT4 LiteRT-LM file from revision
`6d54daa71cfbffba6b2843c08eeb1a27e7430bf0` (584,417,280 bytes).
In the lab, choose Import and select that file. The import verifies size and
SHA-256 before the native engine ever sees it. The app does not download or
redistribute the weights. Remove model deletes the app-private copy, not
the original download.

On a compatible device in airplane mode, submit a generic travel question.
A valid response is a draft, never live source verification. Check response
quality for Hebrew separately, and record device, Android version, latency,
memory, and failure cases before proposing production integration.

[Version-pinned Kotlin API](https://github.com/google-ai-edge/LiteRT-LM/blob/v0.16.1/docs/api/kotlin/getting_started.md)

## App handoff

The app-owned guide retriever supplies public destination/category labels and
up to five `PublicTravelSource` records (title, excerpt, canonical article URL)
to `LocalTravelAssistant.grounded().rank(...)`. Do not pass trip notes,
calendar data or account information into the retriever. The local model
sees only bounded source text, not links. Model commentary is optional
and labeled as generated phrasing, not verified source text. Render source
citations only from the returned original records, never as linkified model
text. Invalid model output, missing weights or a runtime error returns the
retriever's source order with no commentary; an empty retrieval returns no
recommendation. The lab offers an opt-in Wikivoyage search and source links for testing.
Main-app runtime wiring is not included here.
