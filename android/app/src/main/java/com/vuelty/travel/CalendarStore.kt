package com.vuelty.travel

data class CalendarSnapshot(val revision: Long, val events: List<Event>)
data class CalendarChangeSet(val expectedRevision: Long, val upserts: List<Event> = emptyList(), val deletes: Set<String> = emptySet(), val authorizedProtectedIds: Set<String> = emptySet())
sealed interface CalendarResult {
    data class Applied(val snapshot: CalendarSnapshot): CalendarResult
    data class Rejected(val reason: String): CalendarResult
}

/** Only existing protected events that are changed or removed require authorization. */
internal fun changedProtectedIds(previous: Collection<Event>, next: Map<String, Event>): Set<String> =
    previous.filter { it.locked && next[it.id] != it }.mapTo(mutableSetOf()) { it.id }

private const val ProtectedChangeMessage = "Protected event requires explicit confirmation."

/** Single-owner local transaction store, independent of Android UI and storage. */
class CalendarStore(initial: CalendarSnapshot, private val persist: (CalendarSnapshot, Set<String>) -> Boolean, private val historyLimit: Int = 30) {
    var snapshot = initial.copy(events = initial.events.toList())
        private set
    private data class OvernightReplay(
        val reverse: Boolean,
        val write: (revision: Long, reverse: Boolean) -> Boolean,
    )
    private data class HistoryFrame(val events: List<Event>, val overnight: OvernightReplay? = null)
    private val undoStack = ArrayDeque<HistoryFrame>()
    private val redoStack = ArrayDeque<HistoryFrame>()
    init { require(historyLimit > 0); require(initial.events.map { it.id }.distinct().size == initial.events.size) }
    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()

    /** The selected day gained a zone; events and their undo history have not changed. */
    internal fun acceptMetadataRevision(next: CalendarSnapshot): Boolean {
        if (snapshot.revision == Long.MAX_VALUE || next.revision != snapshot.revision + 1 ||
            next.events != snapshot.events
        ) return false
        snapshot = next.copy(events = next.events.toList())
        return true
    }

    fun apply(change: CalendarChangeSet): CalendarResult = apply(change, persist)

    internal fun apply(change: CalendarChangeSet, write: (CalendarSnapshot, Set<String>) -> Boolean): CalendarResult {
        if (change.expectedRevision != snapshot.revision) return reject("Calendar changed. Review the latest schedule.")
        val current = snapshot.events.associateBy { it.id }
        val ids = change.upserts.map { it.id }
        if (ids.distinct().size != ids.size || ids.any { it in change.deletes }) return reject("Invalid change set.")
        if (change.deletes.any { it !in current }) return reject("Event no longer exists.")
        val updates = change.upserts.associateBy { it.id }
        val next = snapshot.events.filterNot { it.id in change.deletes }.map { updates[it.id] ?: it } +
            change.upserts.filter { it.id !in current }
        if (next == snapshot.events) return CalendarResult.Applied(snapshot)
        val protectedIds = changedProtectedIds(snapshot.events, next.associateBy { it.id })
        if (!change.authorizedProtectedIds.containsAll(protectedIds)) return reject(ProtectedChangeMessage)
        for (event in change.upserts) {
            if (current[event.id] != event) validate(event, next)?.let { return reject(it) }
        }
        val previous = snapshot.events
        val result = save(next, protectedIds, write)
        if (result is CalendarResult.Applied) { push(undoStack, HistoryFrame(previous)); redoStack.clear() }
        return result
    }
    /** A separate history frame for the event and its independently stored end-date marker. */
    internal fun applyOvernight(
        revision: Long, before: Event, after: Event,
        write: (revision: Long, reverse: Boolean) -> Boolean,
    ): CalendarResult {
        if (revision != snapshot.revision) return reject("Calendar changed. Review the latest schedule.")
        if (before.locked || snapshot.events.none { it == before } ||
            after != before.copy(start = after.start, end = after.end) || after.end == null
        ) return reject("Invalid overnight change.")
        val previous = snapshot.events
        val updated = previous.map { if (it.id == before.id) after else it }
        val result = save(updated, emptySet()) { _, _ -> write(revision, false) }
        if (result is CalendarResult.Applied) {
            push(undoStack, HistoryFrame(previous, OvernightReplay(true, write)))
            redoStack.clear()
        }
        return result
    }

    fun undo(expectedRevision: Long, authorizeProtected: Boolean = false): CalendarResult =
        replay(expectedRevision, undoStack, redoStack, authorizeProtected)
    fun redo(expectedRevision: Long, authorizeProtected: Boolean = false): CalendarResult =
        replay(expectedRevision, redoStack, undoStack, authorizeProtected)

    private fun replay(revision: Long, source: ArrayDeque<HistoryFrame>, destination: ArrayDeque<HistoryFrame>, authorizeProtected: Boolean): CalendarResult {
        if (revision != snapshot.revision) return reject("Calendar changed. Review the latest schedule.")
        val frame = source.lastOrNull() ?: return reject("Nothing to restore.")
        val next = frame.events
        val previous = snapshot.events
        val protectedIds = changedProtectedIds(previous, next.associateBy { it.id })
        if (protectedIds.isNotEmpty() && !authorizeProtected) return reject(ProtectedChangeMessage)
        val overnight = frame.overnight
        val result = if (overnight == null) save(next, protectedIds)
            else save(next, protectedIds) { _, _ -> overnight.write(revision, overnight.reverse) }
        if (result is CalendarResult.Applied) {
            source.removeLast()
            push(destination, HistoryFrame(previous, overnight?.copy(reverse = !overnight.reverse)))
        }
        return result
    }
    private fun save(next: List<Event>, protectedIds: Set<String>,
        write: (CalendarSnapshot, Set<String>) -> Boolean = persist,
    ): CalendarResult {
        if (snapshot.revision == Long.MAX_VALUE) return reject("Calendar revision exhausted.")
        val candidate = CalendarSnapshot(snapshot.revision + 1, next.toList())
        if (!runCatching { write(candidate, protectedIds) }.getOrDefault(false)) return reject("Local save failed; changes were not applied.")
        snapshot = candidate
        return CalendarResult.Applied(snapshot)
    }
    private fun push(stack: ArrayDeque<HistoryFrame>, value: HistoryFrame) {
        stack.addLast(value)
        while (stack.size > historyLimit) stack.removeFirst()
    }
    private fun reject(message: String) = CalendarResult.Rejected(message)
}
