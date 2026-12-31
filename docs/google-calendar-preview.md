# Google Calendar and Drive connection (Normal Preview, issue #20)

Google connections are optional. A Normal Preview built with both Google
options enabled offers the following actions; the default build keeps them
off. Stable and the AI Preview do not enable these options. Local trips and
file import remain usable without Google.

- **Google Calendar:** choose your Google account and explicitly approve creating
  one separate calendar named Vuelty. No existing calendar is changed. To add a
  trip event, choose an eligible confirmed event, review its title, exact times,
  time zones, location, notes and destination, then select **Add to calendar**.
  This creates only that one event; no invitations, automatic updates, deletions
  or import from your other calendars. If confirmation is uncertain, Vuelty
  does not automatically resend. Reconnect the original account to check the
  existing calendar instead of creating another. Disconnecting here does not
  delete your Google calendar.
- **Google Drive:** use **Import from Google Drive**, choose a supported file
  type and your Google account, then select a single file and review the trip
  before saving. For a linked trip, **Refresh from Google** uses the original
  account and file, with review before applying local changes. Neither action
  edits the source file.

The Normal Preview requests only `calendar.app.created` for the dedicated
calendar and `drive.file` for the selected file. There is no automatic
background or continuous two-way synchronization. Live sign-in, consent,
creation of the dedicated calendar, and transfer on a signed device still
need acceptance testing; unsigned fixtures use synthetic data.

## Developer-only debug connection tests

The following existing test procedure applies to the separately opted-in
debug implementation, not to the Normal Preview's limited event-creation
flow. Debug may expose Google-change review and local-only additions.

To test the connection when Google provisioning is approved:

1. Use a dedicated Google Cloud test project or approved existing Preview project.
   Enable the Google Calendar API; configure the Google Auth consent screen and
   permitted account(s) for testing. Request only
   `https://www.googleapis.com/auth/calendar.app.created`.
2. Register an **Android** OAuth application for `com.vuelty.travel` and the SHA-1
   fingerprint of the certificate that actually signs the test APK. A normal CI
   artifact may be signed with that runner's debug certificate. Do not add secrets
   or service account keys to the app. See
   [Android authorization](https://developer.android.com/identity/authorization)
   and [Calendar scopes](https://developers.google.com/workspace/calendar/api/auth).
3. Build the opted-in debug APK with
   `gradle -PvueltyGoogleCalendarPreview=true :app:assembleDebug` from `android/`.
   On an isolated test device with Play Services, pick an approved test Google
   account in the app, review the requested creation, and approve in Google's UI.
   Verify one secondary calendar named Vuelty, no changes to other calendars, and
   no event writes. Tap **Review Google changes** to preview possible additions
   for the selected trip using Google's supplied clock. Add selected rows only when the
   destination day already has a confirmed time zone matching both of Google’s timestamps.
   To set a day’s clock, select the day in Schedule, tap **Trip settings → Time zone for
   this day**, and explicitly choose and save a named zone. This works offline and does not
   move any event or booking.
   A missing or different zone stays review-only. Dismissing never changes either calendar.
   Apply creates local events only, without touching Google or an existing local event.
   Linked ordinary events can show a read-only comparison when verified versions differ
   or Google explicitly marks the linked event cancelled. It never infers who edited or
   deletes a local event, and hides old comparisons when the trip calendar changes.
   Use **Review an event to send** to separately select an ordinary sightseeing event,
   review the exact title, confirmed clock, chosen account and separate Vuelty calendar,
   then explicitly Send. No notes, bookings or invitations are sent; a replay cannot
   duplicate an event, and any differing existing Google version is left unchanged.
   A later explicit check can reuse the last complete server cursor and review
   after reconnecting the same account on this device. The bounded cache keeps event
   IDs, titles and times plus the incremental cursor in app-private no-backup storage;
   it never stores the OAuth token or raw account/calendar identity. Nothing is
   displayed from it until an authorized Google lookup succeeds. The first review
   after this update uses a full authorized list to establish linked-event markers.
   Restart and
   reconnect the same account; verify no duplicate.
   Declining and returning should leave the app usable offline.
4. **Disconnect here** closes the on-screen access session but retains its device-private
   binding to prevent duplicate creation and clears the saved review. Revoke the app in Google Account settings
   if you want to remove its Google grant. Nothing deletes the Google calendar.
   If creation was interrupted after submission, Vuelty will not retry blindly.
   Do not clear the test app's data to bypass that guard.

## Integrated local status and foreground review

The separate, opt-in foreground reader uses only the selected app-created
calendar and verified account/trip binding. It stages incoming changes for
review; local event changes are observed in the durable journal. The compact
status distinguishes pending local work from remote confirmation. Existing
explicit review and send remain separate; the app does not automatically write
provider events or grant sharing access. Manual actions retain their approval
and duplicate/recovery guards.

Focused integrated QA: [Run 673](https://github.com/alroy214/Vuelty/actions/runs/53033972836)
passed paired unsigned Normal builds (off/on), two JVM fixtures and seven
native fixtures including local receipt recovery and English/Hebrew calendar
swipe. This is test/emulator evidence, not signed-device or real Google account
acceptance.

Remaining before full ongoing sync: explicit writer consent and a conditional
update driver, inbound conflict resolution, linked workbook write verification,
and signed-device provider consent/transfer/recovery. No background sync is running.
