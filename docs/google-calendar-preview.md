# Google Calendar connection (Preview, issue #20)

The ordinary Preview is deliberately unconfigured. Import → Google Calendar explains
that local calendar and file import continue to work. Release has no connection UI
or Google Identity dependency. This connects a separate calendar with an explicit,
review of Google changes, explicit local-only additions, and an optional single-event
upload. No background synchronization or live certification is enabled in this build.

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

Remaining before active sync: signed-device consent and transfer verification,
account-removal/recovery UX. No background sync is running.
