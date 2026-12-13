# Edit an accepted reviewed visit without reusing old evidence

Open the saved garden visit in the calendar, choose Edit, and confirm new
start and end times on that same Paris-local date. The dedicated editor
explains before saving that the original source does not verify the adjusted
time. The original date, source/check timestamp and original time are retained
as historical notes, including after subsequent edits and offline reopening.
The change does not contact a provider, create a booking, or refresh evidence.
Moving the visit to another date or dragging it out of its saved time is not
supported in this slice. Existing bookings still use their existing controls
and protect rules; this path cannot change one.

The saved visit has its own revision-fenced Room update, which changes exactly
its two civil times, resolved interval and source note together. It does not
change the date, title, location, category or any other row. An ambiguous or
skipped Paris time, a known overlap, any relevant unknown event timing,
a contradictory saved day zone or a changed revision rejects the edit without
changing the calendar. The generic calendar write rejects direct changes to
an existing reviewed-visit row. Source provenance and original reviewed times
do not get replaced or treated as current evidence after an edit.

The Android test uses the existing fixture-only source and a disposable Room
file. It explicitly saves a time change in the real calendar, reopens the file
offline again, checks the warning and original source, and compares the
protected booking's row unchanged. Separate Room tests exercise stale
revision, wrong date, generic-write bypass and approved booking conflict.
