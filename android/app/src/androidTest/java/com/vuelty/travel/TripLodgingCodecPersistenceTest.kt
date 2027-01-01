package com.vuelty.travel

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TripLodgingCodecPersistenceTest {
    @Test fun exactV1PersistedCellsSurviveMixedV2EncodingWithoutNativeProjection(){
        val first=LocalDate.of(2031,6,1)
        val trip=DriveSyncTrip("lodging-fixture","Trip",first,first.plusDays(3),"City",1,null,"EUR","ALL")
        val old=TripSyncExtras.Row(TripSyncExtras.Kind.STAY,trip.tripUid,"old",mapOf(
            "check_in" to first.toString(),"check_out" to first.plusDays(1).toString(),
            "city" to "City","area" to "Area","scenario" to "ALL","status" to "PLAN"),1,false)
        val native=Stay("new","Hôtel",first.plusDays(1),first.plusDays(2),"Address","Ref")
        val fresh=TripSyncExtras.fromNativeStay(trip.tripUid,native,2)
        val legacy=TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,emptyList()),
            TripSyncExtras.Snapshot(trip.tripUid,trip.startDate,trip.endDate,listOf(old),emptyList(),emptyList()))
        val before=TripSyncPersistence.encode(legacy)
        val oldCells=before.single{it.section=="STAY"}
        val expectedOld=org.json.JSONArray().also{json->listOf("vuelty-sync-proposal/1","lodging-fixture",
            "old","2031-06-01","2031-06-02","City","Area","ALL","PLAN","1","false").forEach{json.put(it)}}.toString()
        assertEquals(expectedOld,oldCells.cells)
        val mixed=legacy.copy(extras=legacy.extras.copy(stays=listOf(fresh,old)))
        val encoded=TripSyncPersistence.encode(mixed)
        assertEquals(before,encoded.filter{it.rowUid!="new"})
        val restored=TripSyncPersistence.decode(trip.tripUid,encoded)
        assertEquals(mixed,restored)
        assertEquals(native,TripSyncExtras.nativeStay(restored.extras.stays.first()))
        assertNull(TripSyncExtras.nativeStay(restored.extras.stays.last()))
        assertEquals(encoded,TripSyncPersistence.encode(restored))
        assertEquals(TripSyncPersistence.payloadHash(encoded),TripSyncPersistence.payloadHash(TripSyncPersistence.encode(restored)))
        assertTrue(runCatching{TripSyncPersistence.decode("foreign",encoded)}.isFailure)
    }
}
