package com.vuelty.travel

data class CalendarSnapshot(val revision: Long, val events: List<Event>)
data class CalendarChangeSet(val expectedRevision: Long, val upserts: List<Event> = emptyList(), val deletes: Set<String> = emptySet(), val authorizedProtectedIds: Set<String> = emptySet())
sealed interface CalendarResult {
    data class Applied(val snapshot: CalendarSnapshot): CalendarResult
    data class Rejected(val reason: String): CalendarResult
}

/** Single-owner local transaction store, independent of Android UI and storage. */
class CalendarStore(initial: CalendarSnapshot, private val persist: (CalendarSnapshot) -> Boolean, private val historyLimit: Int = 30) {
    var snapshot = initial.copy(events = initial.events.toList())
        private set
    private val undoStack = ArrayDeque<List<Event>>()
    private val redoStack = ArrayDeque<List<Event>>()
    init { require(historyLimit > 0); require(initial.events.map { it.id }.distinct().size == initial.events.size) }
    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()

    fun apply(change: CalendarChangeSet): CalendarResult {
        if (change.expectedRevision != snapshot.revision) return reject("Calendar changed. Review the latest schedule.")
        val current = snapshot.events.associateBy { it.id }
        val ids = change.upserts.map { it.id }
        if (ids.distinct().size != ids.size || ids.any { it in change.deletes }) return reject("Invalid change set.")
        if (change.deletes.any { it !in current }) return reject("Event no longer exists.")
        val updates = change.upserts.associateBy { it.id }
        val next = snapshot.events.filterNot { it.id in change.deletes }.map { updates[it.id] ?: it } +
            change.upserts.filter { it.id !in current }
        if (next == snapshot.events) return CalendarResult.Applied(snapshot)
        protectedError(next, change.authorizedProtectedIds)?.let { return reject(it) }
        for (event in change.upserts) {
            if (current[event.id] != event) validate(event, next)?.let { return reject(it) }
        }
        val previous = snapshot.events
        val result = save(next)
        if (result is CalendarResult.Applied) { push(undoStack, previous); redoStack.clear() }
        return result
    }
    fun undo(expectedRevision: Long, authorizeProtected: Boolean = false): CalendarResult =
        replay(expectedRevision, undoStack, redoStack, authorizeProtected)
    fun redo(expectedRevision: Long, authorizeProtected: Boolean = false): CalendarResult =
        replay(expectedRevision, redoStack, undoStack, authorizeProtected)

    private fun replay(revision: Long, source: ArrayDeque<List<Event>>, destination: ArrayDeque<List<Event>>, authorizeProtected: Boolean): CalendarResult {
        if (revision != snapshot.revision) return reject("Calendar changed. Review the latest schedule.")
        val next = source.lastOrNull() ?: return reject("Nothing to restore.")
        val previous = snapshot.events
        val allowed = if (authorizeProtected) previous.filter { it.locked }.map { it.id }.toSet() else emptySet()
        protectedError(next, allowed)?.let { return reject(it) }
        val result = save(next)
        if (result is CalendarResult.Applied) { source.removeLast(); push(destination, previous) }
        return result
    }
    private fun protectedError(next: List<Event>, allowed: Set<String>): String? {
        val byId = next.associateBy { it.id }
        return if (snapshot.events.any { it.locked && byId[it.id] != it && it.id !in allowed })
            "Protected event requires explicit confirmation." else null
    }
    private fun save(next: List<Event>): CalendarResult {
        val candidate = CalendarSnapshot(snapshot.revision + 1, next.toList())
        if (!runCatching { persist(candidate) }.getOrDefault(false)) return reject("Local save failed; changes were not applied.")
        snapshot = candidate
        return CalendarResult.Applied(snapshot)
    }
    private fun push(stack: ArrayDeque<List<Event>>, value: List<Event>) {
        stack.addLast(value)
        while (stack.size > historyLimit) stack.removeFirst()
    }
    private fun reject(message: String) = CalendarResult.Rejected(message)
}
