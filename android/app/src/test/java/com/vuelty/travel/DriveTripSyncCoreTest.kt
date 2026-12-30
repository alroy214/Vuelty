package com.vuelty.travel

import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class DriveTripSyncCoreTest {
    private val day = LocalDate.of(2031, 2, 9)
    private val trip = DriveSyncTrip("synthetic-trip", "נסיעת בדיקה", day, day.plusDays(21),
        "Example destinations", 1, BigDecimal("1200"), "EUR", "route-a")
    private val start = DriveSyncEndpoint(day, LocalTime.of(23, 0), ZoneId.of("Europe/Paris"), ZoneOffset.ofHours(1))
    private val end = DriveSyncEndpoint(day.plusDays(1), LocalTime.of(3, 0), ZoneId.of("Europe/Athens"), ZoneOffset.ofHours(2))
    private val event = DriveSyncEvent(trip.tripUid, "fixture-01", start, end, "נסיעה, trayecto", Category.TRANSIT,
        "#1E63A3", "Example city", "Example place", "Nota\nהערה", DriveSyncStatus.PLAN,
        DriveSyncPrecision.PROPOSED, "ALL", true, 3, "train", false, false)
    private fun snapshot(vararg rows: DriveSyncEvent, metadata: DriveSyncTrip = trip) = DriveSyncSnapshot(metadata, rows.toList())
    private fun decode(vararg rows: DriveSyncEvent) = DriveTripSyncSchema.decode(DriveTripSyncSchema.tripHeaders,
        DriveTripSyncSchema.encodeTrip(trip), DriveTripSyncSchema.eventHeaders, rows.map(DriveTripSyncSchema::encodeEvent))
    private fun plan(old: DriveSyncSnapshot, left: DriveSyncSnapshot, right: DriveSyncSnapshot) =
        DriveTripSyncMerge.plan(old, left, right)

    @Test fun exactSchemaRoundtripHasAll69SyntheticPlansAndPreservesUserScenariosAndUnicode() {
        val rows = (1..69).map { index ->
            val category = Category.entries[index % Category.entries.size]
            event.copy(eventUid = "fixture-$index", category = category, colorHex = DriveTripSyncSchema.lightColor(category),
                scenario = if (index % 3 == 0) "route-b" else "ALL", includeDefault = index % 3 != 0,
                status = if (index <= 2) DriveSyncStatus.CONFIRMED else DriveSyncStatus.PLAN,
                timePrecision = if (index <= 2) DriveSyncPrecision.CONFIRMED else DriveSyncPrecision.PROPOSED)
        }
        val decoded = decode(*rows.toTypedArray())
        assertTrue(trip.sameContent(decoded.trip))
        assertEquals(rows, decoded.events)
        assertEquals(25, DriveTripSyncSchema.eventHeaders.size)
        assertEquals(10, DriveTripSyncSchema.tripHeaders.size)
        assertEquals(listOf("#6154A9", "#1E63A3", "#086E66", "#984E12", "#98446E", "#4B6669"),
            Category.entries.map(DriveTripSyncSchema::lightColor))
        assertEquals(listOf("#C3B8FC", "#90CCFF", "#74DFCD", "#FFB681", "#F5A9D0", "#B3C8C9"),
            Category.entries.map(DriveTripSyncSchema::darkColor))
    }

    @Test fun missingTimeAndOffsetRemainUnresolvedAndConfirmedCannotInventInstants() {
        val draft = event.copy(start = DriveSyncEndpoint(day, null, ZoneId.of("Europe/Paris"), null),
            end = null, timePrecision = DriveSyncPrecision.CANDIDATE, status = DriveSyncStatus.CANDIDATE)
        assertEquals(draft, decode(draft).events.single())
        assertNull(draft.start.resolved())
        assertThrows(IllegalArgumentException::class.java) { DriveTripSyncSchema.validateEvent(draft.copy(timePrecision = DriveSyncPrecision.CONFIRMED)) }
        assertThrows(IllegalArgumentException::class.java) { DriveTripSyncSchema.validateEvent(draft.copy(locked = true)) }
        assertEquals(3L, java.time.Duration.between(start.resolved()!!.instant, end.resolved()!!.instant).toHours())
    }

    @Test fun duplicateIDsWrongTripHeaderSchemaAndBoundsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { decode(event, event) }
        assertThrows(IllegalArgumentException::class.java) { decode(event.copy(tripUid = "other-trip")) }
        val row = DriveTripSyncSchema.encodeEvent(event)
        val badHeader = DriveTripSyncSchema.eventHeaders.toMutableList().apply { this[1] = this[0] }
        assertThrows(IllegalArgumentException::class.java) { DriveTripSyncSchema.decode(DriveTripSyncSchema.tripHeaders,
            DriveTripSyncSchema.encodeTrip(trip), badHeader, listOf(row)) }
        val badVersion = row.toMutableList().apply { this[0] = "unknown/99" }
        assertThrows(IllegalArgumentException::class.java) { DriveTripSyncSchema.decode(DriveTripSyncSchema.tripHeaders,
            DriveTripSyncSchema.encodeTrip(trip), DriveTripSyncSchema.eventHeaders, listOf(badVersion)) }
        assertThrows(IllegalArgumentException::class.java) { DriveTripSyncSchema.validateEvent(event.copy(notes = "x".repeat(4097))) }
        assertThrows(IllegalArgumentException::class.java) { DriveTripSyncSchema.validateEvent(event.copy(colorHex = "#000000")) }
        assertThrows(IllegalArgumentException::class.java) { DriveTripSyncSchema.decode(DriveTripSyncSchema.tripHeaders,
            DriveTripSyncSchema.encodeTrip(trip), DriveTripSyncSchema.eventHeaders, List(501) { row }) }
        val permuted = DriveTripSyncSchema.eventHeaders.reversed()
        assertEquals(event, DriveTripSyncSchema.decode(DriveTripSyncSchema.tripHeaders, DriveTripSyncSchema.encodeTrip(trip),
            permuted, listOf(row.reversed())).events.single())
    }

    @Test fun invalidZoneOffsetDstGapAndNegativeElapsedTimeAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { DriveTripSyncSchema.validateEvent(event.copy(start = start.copy(offset = ZoneOffset.ofHours(3)))) }
        val gap = DriveSyncEndpoint(LocalDate.of(2031, 3, 30), LocalTime.of(2, 30), ZoneId.of("Europe/Paris"), null)
        assertThrows(IllegalArgumentException::class.java) { DriveTripSyncSchema.validateEvent(event.copy(start = gap, end = null)) }
        val repeated = DriveSyncEndpoint(LocalDate.of(2031, 10, 26), LocalTime.of(2, 30), ZoneId.of("Europe/Paris"), null)
        DriveTripSyncSchema.validateEvent(event.copy(start = repeated, end = null))
        assertNull(repeated.resolved())
        assertThrows(IllegalArgumentException::class.java) { DriveTripSyncSchema.validateEvent(event.copy(end = start)) }
        val validRepeated = repeated.copy(offset = ZoneOffset.ofHours(2))
        assertNotNull(validRepeated.resolved())
    }

    @Test fun noOpAndCosmeticRevisionChangeNeverRequestWrites() {
        val result = plan(snapshot(event), snapshot(event.copy(revision = 4)), snapshot(event.copy(revision = 8)))
        assertFalse(result.needsReview)
        assertEquals(8L, result.candidates.single().row.revision)
        assertFalse(result.candidates.single().needsLocalWrite)
        assertFalse(result.candidates.single().needsRemoteWrite)
        assertFalse(result.candidates.single().baseChanged)
        val repeated = plan(snapshot(event), snapshot(event), snapshot(event))
        assertFalse(repeated.needsReview)
    }

    @Test fun nonOverlappingFieldsMergeAndSameFieldConflictRetainsAllVersions() {
        val lhs = event.copy(notes = "local edit", revision = 4)
        val rhs = event.copy(location = "remote edit", revision = 4)
        val result = plan(snapshot(event), snapshot(lhs), snapshot(rhs))
        assertTrue(result.conflicts.isEmpty())
        val c = result.candidates.single()
        assertEquals("local edit", c.row.notes); assertEquals("remote edit", c.row.location)
        assertTrue(c.needsLocalWrite); assertTrue(c.needsRemoteWrite); assertTrue(c.baseChanged)
        assertEquals(5L, c.row.revision)
        val noRepeat = plan(snapshot(c.row), snapshot(c.row), snapshot(c.row))
        assertFalse(noRepeat.needsReview)
        val remoteSameField = event.copy(notes = "other edit", revision = 4)
        val conflict = plan(snapshot(event), snapshot(lhs), snapshot(remoteSameField)).conflicts.single()
        assertEquals(DriveSyncConflictKind.BOTH_CHANGED, conflict.kind)
        assertEquals(setOf("notes"), conflict.fields)
        assertEquals(event, conflict.base); assertEquals(lhs, conflict.local); assertEquals(remoteSameField, conflict.remote)
    }

    @Test fun unilateralEditWithUnchangedRowRevisionDoesNotMintUnsharedMetadata() {
        val remote = event.copy(title = "manual edit")
        val c = plan(snapshot(event), snapshot(event), snapshot(remote)).candidates.single()
        assertEquals(event.revision, c.row.revision)
        assertTrue(c.needsLocalWrite); assertFalse(c.needsRemoteWrite)
        assertFalse(plan(snapshot(c.row), snapshot(c.row), snapshot(remote)).needsReview)
    }

    @Test fun identicalChangesDoNotDuplicateAndRemoteInsertRemainsProposal() {
        val identical = event.copy(title = "new title", revision = 3)
        val result = plan(snapshot(event), snapshot(identical), snapshot(identical))
        assertFalse(result.needsReview)
        assertTrue(result.candidates.single().baseChanged)
        val new = event.copy(eventUid = "fixture-new", revision = 0)
        val addition = plan(snapshot(event), snapshot(event), snapshot(event, new))
        val candidate = addition.candidates.single { it.row.eventUid == new.eventUid }
        assertTrue(candidate.needsLocalWrite); assertFalse(candidate.needsRemoteWrite)
        assertFalse(candidate.row.locked); assertTrue(addition.needsReview)
        val duplicate = plan(snapshot(event), snapshot(event, new), snapshot(event, new))
        assertFalse(duplicate.needsReview); assertEquals(2, duplicate.candidates.size)
        val different = new.copy(title = "different")
        assertEquals(DriveSyncConflictKind.ID_COLLISION,
            plan(snapshot(event), snapshot(event, new), snapshot(event, different)).conflicts.single().kind)
    }

    @Test fun missingRowsTombstonesAndLocksNeverAuthorizeWrites() {
        val missing = plan(snapshot(event), snapshot(event), snapshot())
        assertEquals(DriveSyncConflictKind.MISSING_ROW, missing.conflicts.single().kind)
        assertTrue(missing.candidates.isEmpty())
        val tombstone = event.copy(deleted = true)
        assertEquals(DriveSyncConflictKind.EXPLICIT_TOMBSTONE,
            plan(snapshot(event), snapshot(event), snapshot(tombstone)).conflicts.single().kind)
        val protected = event.copy(status = DriveSyncStatus.CONFIRMED, timePrecision = DriveSyncPrecision.CONFIRMED, locked = true)
        assertEquals(DriveSyncConflictKind.PROTECTED_CHANGE,
            plan(snapshot(protected), snapshot(protected), snapshot(protected.copy(title = "changed"))).conflicts.single().kind)
        assertEquals(DriveSyncConflictKind.PROTECTED_CHANGE,
            plan(snapshot(), snapshot(), snapshot(protected)).conflicts.single().kind)
    }

    @Test fun endpointIsAtomicAndMergedIntervalCannotBecomeInvalid() {
        val left = event.copy(start = start.copy(time = LocalTime.of(22, 0)))
        val right = event.copy(start = start.copy(time = LocalTime.of(21, 0)))
        assertEquals(setOf("start_endpoint"), plan(snapshot(event), snapshot(left), snapshot(right)).conflicts.single().fields)
        val lateStart = event.copy(start = start.copy(date = day.plusDays(1), time = LocalTime.of(1, 30)))
        val earlyEnd = event.copy(end = end.copy(time = LocalTime.of(1, 0)))
        // Each branch retains a positive interval; their combination is negative in UTC.
        DriveTripSyncSchema.validateEvent(lateStart); DriveTripSyncSchema.validateEvent(earlyEnd)
        assertEquals(DriveSyncConflictKind.INVALID_COMBINATION,
            plan(snapshot(event), snapshot(lateStart), snapshot(earlyEnd)).conflicts.single().kind)
    }

    @Test fun tripFieldsAreMergedAndTripConflictBlocksReviewEvenWithoutAnyEvents() {
        val left = trip.copy(title = "new title")
        val right = trip.copy(selectedScenario = "route-b")
        val result = plan(snapshot(event), snapshot(event, metadata = left), snapshot(event, metadata = right))
        val mergedTrip = checkNotNull(result.trip)
        assertEquals("new title", mergedTrip.title); assertEquals("route-b", mergedTrip.selectedScenario)
        assertTrue(result.tripNeedsLocalWrite); assertTrue(result.tripNeedsRemoteWrite); assertTrue(result.needsReview)
        val conflict = plan(snapshot(), snapshot(metadata = left), snapshot(metadata = trip.copy(title = "remote title")))
        assertEquals(setOf("title"), conflict.tripConflict!!.fields); assertNull(conflict.trip); assertTrue(conflict.needsReview)
    }

    @Test fun staleRevisionAndExhaustedRevisionAreNotOptimisticallyAccepted() {
        val stale = event.copy(title = "old divergent data", revision = 2)
        assertEquals(DriveSyncConflictKind.STALE_REVISION,
            plan(snapshot(event), snapshot(event), snapshot(stale)).conflicts.single().kind)
        val last = event.copy(revision = Long.MAX_VALUE)
        val altered = last.copy(title = "another edit")
        assertEquals(DriveSyncConflictKind.REVISION_EXHAUSTED,
            plan(snapshot(last), snapshot(last), snapshot(altered)).conflicts.single().kind)
    }

    @Test fun independentBudgetAmountAndCurrencyChangesRequireJointReview() {
        val base = trip.copy(budgetAmount = java.math.BigDecimal("100"), currency = "EUR")
        val left = base.copy(budgetAmount = java.math.BigDecimal("200"))
        val right = base.copy(currency = "USD")
        val result = plan(snapshot(metadata = base), snapshot(metadata = left), snapshot(metadata = right))
        assertNull(result.trip)
        assertEquals(setOf("budget_money"), result.tripConflict!!.fields)
        assertFalse(result.tripNeedsLocalWrite || result.tripNeedsRemoteWrite)
    }

    @Test fun validInputsCannotProduceAnOversizedMergedRowUnion() {
        val left = List(260) { event.copy(eventUid = "left-$it") }
        val right = List(260) { event.copy(eventUid = "right-$it") }
        val result = plan(snapshot(), DriveSyncSnapshot(trip,left), DriveSyncSnapshot(trip,right))
        assertNull(result.trip)
        assertEquals(setOf("workbook_limits"),result.tripConflict!!.fields)
        assertTrue(result.candidates.isEmpty())
        assertEquals(520,result.conflicts.size)
        assertTrue(result.conflicts.all { it.kind == DriveSyncConflictKind.WORKBOOK_LIMIT })
    }

    @Test fun validInputsCannotProduceAnOversizedMergedByteUnion() {
        val notes = "x".repeat(4096)
        val left = List(245) { event.copy(eventUid = "left-$it",notes=notes) }
        val right = List(245) { event.copy(eventUid = "right-$it",notes=notes) }
        val result = plan(snapshot(), DriveSyncSnapshot(trip,left), DriveSyncSnapshot(trip,right))
        assertNull(result.trip)
        assertEquals(setOf("workbook_limits"),result.tripConflict!!.fields)
        assertTrue(result.candidates.isEmpty())
        assertEquals(490,result.conflicts.size)
    }
}
