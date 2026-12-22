# Planned overnight edit persistence (#11)

The editor prepares a reversible one-row transition only for a changed, conflict-free existing planned overnight entry. Preparation uses the same Room transaction as the checked draft, including the canonical old row and marker, the original independently confirmed zones, and the strict resolved endpoint intervals. No save is performed. Protected, overlapping and unresolved rows cannot yield a transition.

## Required persistence work

1. Extend calendar history to record typed ordinary-event snapshots and exactly one overnight transition per history entry. Preserve interleaving and the existing history limit. On failed write, leave both stacks and the in-memory revision untouched. Do not treat the overnight operation as a metadata-only revision, nor keep a separate user-facing undo stack.
2. Route the typed operation through a dedicated Room transaction. Re-read and compare exact trip revision and row/marker, resolve both stored day zones and offsets again, repeat eligibility and occupancy checks, then compare-and-advance the trip revision, update only the two clocks, and upsert the exact marker in the same transaction. On any post-advance mismatch, throw for transaction rollback. Undo/redo must use the same transaction with inverted state and the current history revision.
3. Keep ordinary calendar validation unchanged. It still rejects altered marked timings through the same-day model. Guard generic persistence against marked-row changes that could orphan an end-date marker, while allowing unrelated rows to be saved. Do not send protected bookings, provider rows, transfers, generated schedules or calendar exports through this writer.
4. Only after the Room and history contract is wired, enable Save in the native editor. Verify persistence, stale/overlapping/no-zone denial, undo/redo through intervening ordinary changes, and no booking/provider writes.

No schema migration is required for the exact pair: the end marker already lives in metadata. The dependency is coordinated history and persistence, not creating a second calendar store.
