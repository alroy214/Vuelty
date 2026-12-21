# Vuelty Preview: on-device travel model

From the calendar's Ask sheet choose **On-device model**. The existing calendar
assistant remains unchanged. This panel has no trip, booking, calendar, account,
or private-notes input. Answers cannot edit the itinerary.

Import the same pinned, unbundled Gemma 3 1B INT4 LiteRT-LM model described
in [the existing lab's instructions](../prototype/local-llm/README.md).
Vuelty verifies the file before opening it and stores it in app-private
no-backup storage. The original file in the picker is not modified.

The search switch is off by default and resets when the panel closes.
If enabled, only an explicitly entered public destination can be sent, only to
Wikivoyage, and only if the local model requests a search. The question and
model answer stay on the device. Result links come from validated source records,
not model-generated URLs. No cloud model or automatic download is used.

Native runtime only in development and Preview distributions; Stable does not
depend on it. Model weights are never bundled. An actual response on ARM64
and an online query need device acceptance, not just a successful APK build.

The Preview implementation ports the lab in #205 at
`4db0896585694de83e72ef55de95951bc7cf32a6`; the two test apps have separate
model stores because Android applications cannot share their private files.
