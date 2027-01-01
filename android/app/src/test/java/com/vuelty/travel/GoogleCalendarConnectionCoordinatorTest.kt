package com.vuelty.travel

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GoogleCalendarConnectionCoordinatorTest {
    private val account = "fixture@example.invalid"
    private val created = "fixture-created@group.calendar.google.com"
    private class Memory : GoogleCalendarBindingStore {
        var saved: GoogleCalendarBinding? = null
        var dropsWrites = false
        var dropsReceipts = false
        override fun load() = saved
        override fun save(binding: GoogleCalendarBinding) { if (!dropsWrites && !(dropsReceipts && binding.etag != null)) saved = binding }
    }
    private class Fixture(vararg replies: GoogleCalendarResponse) : GoogleCalendarTransport {
        val calls = mutableListOf<GoogleCalendarRequest>()
        val responses = ArrayDeque(replies.toList())
        override fun exchange(request: GoogleCalendarRequest, accessToken: String): GoogleCalendarResponse {
            calls += request
            return responses.removeFirst()
        }
        fun session() = VueltyGoogleCalendarSession.fromGoogleConsent(
            setOf(VUELTY_GOOGLE_CALENDAR_SCOPE), "fixture-token", this)
    }
    private fun calendar(id: String) = GoogleCalendarResponse(200, JSONObject().put("id", id))

    @Test
    fun processReopensSameAccountAndExistingCalendarWithoutCreatingOrListingOtherCalendars() {
        val disk = Memory()
        val setup = GoogleCalendarConnectionCoordinator(disk)
        val fixture = Fixture(calendar(created), calendar(created))
        assertEquals(GoogleCalendarConnectionChoice.CREATE, setup.choice(account))
        val live = fixture.session()
        setup.connectAfterApproval(account, GoogleCalendarConnectionChoice.CREATE, live)
        assertEquals(created, disk.load()!!.calendarId)
        assertFalse(disk.load().toString().contains(account))
        live.disconnect()
        val restart = GoogleCalendarConnectionCoordinator(disk)
        assertEquals(GoogleCalendarConnectionChoice.DIFFERENT_ACCOUNT, restart.choice("other@example.invalid"))
        assertThrows(IllegalStateException::class.java) {
            restart.connectAfterApproval("other@example.invalid", GoogleCalendarConnectionChoice.RECONNECT, fixture.session())
        }
        assertEquals(1, fixture.calls.size)
        assertEquals(GoogleCalendarConnectionChoice.RECONNECT, restart.choice(account))
        restart.connectAfterApproval(account, GoogleCalendarConnectionChoice.RECONNECT, fixture.session())
        assertEquals(listOf(GoogleCalendarMethod.POST, GoogleCalendarMethod.GET), fixture.calls.map { it.method })
        assertEquals("/calendar/v3/calendars/$created", fixture.calls[1].uri.path)
        assertEquals("fields=id", fixture.calls[1].uri.query)
    }

    @Test
    fun ambiguousRemoteFailureSurvivesRestartAndDoesNotAllowDuplicateCreate() {
        val disk = Memory()
        val fixture = Fixture(GoogleCalendarResponse(503))
        assertThrows(GoogleCalendarFailure::class.java) {
            GoogleCalendarConnectionCoordinator(disk)
                .connectAfterApproval(account, GoogleCalendarConnectionChoice.CREATE, fixture.session())
        }
        assertNull(disk.load()!!.calendarId)
        val restart = GoogleCalendarConnectionCoordinator(disk)
        assertEquals(GoogleCalendarConnectionChoice.CREATION_UNCERTAIN, restart.choice(account))
        assertThrows(IllegalStateException::class.java) {
            restart.connectAfterApproval(account, GoogleCalendarConnectionChoice.CREATE, fixture.session())
        }
        assertEquals(1, fixture.calls.size)
    }

    @Test
    fun failureToPersistCreationMarkerPreventsAnyRemoteWrite() {
        val disk = Memory().apply { dropsWrites = true }
        val fixture = Fixture()
        assertThrows(IllegalStateException::class.java) {
            GoogleCalendarConnectionCoordinator(disk)
                .connectAfterApproval(account, GoogleCalendarConnectionChoice.CREATE, fixture.session())
        }
        assertTrue(fixture.calls.isEmpty())
    }

    @Test
    fun unexpectedCalendarIdentityNeverRebindsOrFallsBackToCreating() {
        val disk = Memory().apply {
            save(GoogleCalendarBinding(GoogleCalendarConnectionCoordinator.accountKey(account), created))
        }
        val fixture = Fixture(calendar("other@group.calendar.google.com"))
        assertThrows(java.io.IOException::class.java) {
            GoogleCalendarConnectionCoordinator(disk)
                .connectAfterApproval(account, GoogleCalendarConnectionChoice.RECONNECT, fixture.session())
        }
        assertEquals(created, disk.load()!!.calendarId)
        assertFalse(validVueltyCalendarId("primary"))
        assertEquals(listOf(GoogleCalendarMethod.GET), fixture.calls.map { it.method })
    }

    private fun verified(id: String = created, etag: String = "\"etag-first\"") =
        GoogleCalendarResponse(200, JSONObject().put("id", id).put("etag", etag))

    @Test
    fun receiptPersistsOnlyAfterExactReadbackAndRestartNeverCreatesAgain() {
        val disk = Memory()
        val fixture = Fixture(calendar(created), verified(), verified(etag = "\"etag-second\""))
        val setup = GoogleCalendarConnectionCoordinator(disk)
        val live = fixture.session()
        val first = setup.connectAfterApprovalWithReceipt(account, GoogleCalendarConnectionChoice.CREATE, live) { 100L }
        assertEquals(GoogleCalendarBinding(GoogleCalendarConnectionCoordinator.accountKey(account), created, "\"etag-first\"", 100L), first)
        assertEquals(first, disk.load())
        assertEquals(created, live.verifiedCalendarId())
        live.disconnect()
        // Exercise the actual persisted wire representation, not only an in-memory object.
        disk.saved = decodeGoogleCalendarBinding(encodeGoogleCalendarBinding(first))
        val restart = GoogleCalendarConnectionCoordinator(disk)
        assertEquals(GoogleCalendarConnectionChoice.RECONNECT, restart.choice(account))
        val second = restart.connectAfterApprovalWithReceipt(account, GoogleCalendarConnectionChoice.RECONNECT, fixture.session()) { 200L }
        assertEquals(first.copy(etag = "\"etag-second\"", verifiedAtEpochMillis = 200L), second)
        assertEquals(second, disk.load())
        assertEquals(listOf(GoogleCalendarMethod.POST, GoogleCalendarMethod.GET, GoogleCalendarMethod.GET), fixture.calls.map { it.method })
        assertEquals("/calendar/v3/calendars", fixture.calls[0].uri.path)
        assertEquals("fields=id", fixture.calls[0].uri.query)
        val initial = fixture.calls[0].body!!
        assertEquals("Vuelty", initial.getString("summary"))
        val palette = initial.getJSONObject("labelProperties").getJSONArray("eventLabels")
        assertEquals(6, palette.length())
        assertEquals(TripCalendarSyncPlan.calendarCategoryLabels().map { it.json() }, (0 until palette.length()).map { i ->
            val item = palette.getJSONObject(i)
            mapOf("id" to item.getString("id"), "name" to item.getString("name"), "backgroundColor" to item.getString("backgroundColor"))
        })
        assertTrue(fixture.calls[0].freshMirror)
        fixture.calls.drop(1).forEach { call ->
            assertEquals("/calendar/v3/calendars/$created", call.uri.path)
            assertEquals("fields=id,etag", call.uri.query)
            assertNull(call.body)
        }
    }

    @Test
    fun successfulCreateFailedGetKeepsKnownIdAndRetriesOnlyReadback() {
        val disk = Memory()
        val fixture = Fixture(calendar(created), GoogleCalendarResponse(503), verified())
        val live = fixture.session()
        assertThrows(GoogleCalendarFailure::class.java) {
            GoogleCalendarConnectionCoordinator(disk).connectAfterApprovalWithReceipt(account, GoogleCalendarConnectionChoice.CREATE, live) { 100L }
        }
        assertNull(live.verifiedCalendarId())
        assertEquals(created, disk.load()!!.calendarId)
        assertNull(disk.load()!!.etag)
        val restart = GoogleCalendarConnectionCoordinator(disk)
        assertEquals(GoogleCalendarConnectionChoice.RECONNECT, restart.choice(account))
        restart.connectAfterApprovalWithReceipt(account, GoogleCalendarConnectionChoice.RECONNECT, fixture.session()) { 200L }
        assertEquals(listOf(GoogleCalendarMethod.POST, GoogleCalendarMethod.GET, GoogleCalendarMethod.GET), fixture.calls.map { it.method })
    }

    @Test
    fun ambiguousPostAndWrongAccountNeverSendAnotherRequest() {
        val disk = Memory()
        val fixture = Fixture(GoogleCalendarResponse(503))
        assertThrows(GoogleCalendarFailure::class.java) {
            GoogleCalendarConnectionCoordinator(disk).connectAfterApprovalWithReceipt(account, GoogleCalendarConnectionChoice.CREATE, fixture.session())
        }
        val restart = GoogleCalendarConnectionCoordinator(disk)
        assertEquals(GoogleCalendarConnectionChoice.CREATION_UNCERTAIN, restart.choice(account))
        assertEquals(GoogleCalendarConnectionChoice.DIFFERENT_ACCOUNT, restart.choice("different@example.invalid"))
        assertThrows(IllegalStateException::class.java) {
            restart.connectAfterApprovalWithReceipt(account, GoogleCalendarConnectionChoice.CREATE, fixture.session())
        }
        assertThrows(IllegalStateException::class.java) {
            restart.connectAfterApprovalWithReceipt("different@example.invalid", GoogleCalendarConnectionChoice.RECONNECT, fixture.session())
        }
        assertEquals(listOf(GoogleCalendarMethod.POST), fixture.calls.map { it.method })
    }

    @Test
    fun wrongIdAndMissingOrMalformedEtagDoNotReplacePreviousReceipt() {
        val original = GoogleCalendarBinding(GoogleCalendarConnectionCoordinator.accountKey(account), created, "\"prior\"", 50L)
        val disk = Memory().apply { save(original) }
        val fixture = Fixture(verified("other@group.calendar.google.com"), calendar(created), verified(etag = " "),
            GoogleCalendarResponse(200, JSONObject().put("id", created).put("etag", 12)),
            verified(etag = "*"), verified(etag = "W/\"weak\""),
            verified(etag = "\"one\",\"two\""), verified(etag = "unquoted"))
        repeat(8) {
            val live = fixture.session()
            assertThrows(java.io.IOException::class.java) {
                GoogleCalendarConnectionCoordinator(disk).connectAfterApprovalWithReceipt(account, GoogleCalendarConnectionChoice.RECONNECT, live) { 100L }
            }
            assertNull(live.verifiedCalendarId())
            assertEquals(original, disk.load())
        }
        assertTrue(fixture.calls.all { it.method == GoogleCalendarMethod.GET && it.uri.path == "/calendar/v3/calendars/$created" })
    }

    @Test
    fun failureToPersistReceiptDoesNotConnectButRetainsKnownId() {
        val disk = Memory().apply { dropsReceipts = true }
        val fixture = Fixture(calendar(created), verified())
        val live = fixture.session()
        assertThrows(IllegalStateException::class.java) {
            GoogleCalendarConnectionCoordinator(disk).connectAfterApprovalWithReceipt(account, GoogleCalendarConnectionChoice.CREATE, live) { 100L }
        }
        assertNull(live.verifiedCalendarId())
        assertEquals(created, disk.load()!!.calendarId)
        assertNull(disk.load()!!.etag)
        assertEquals(GoogleCalendarConnectionChoice.RECONNECT, GoogleCalendarConnectionCoordinator(disk).choice(account))
    }

    @Test
    fun missingPendingPersistencePreventsPostInReceiptPath() {
        val disk = Memory().apply { dropsWrites = true }
        val fixture = Fixture()
        assertThrows(IllegalStateException::class.java) {
            GoogleCalendarConnectionCoordinator(disk).connectAfterApprovalWithReceipt(account, GoogleCalendarConnectionChoice.CREATE, fixture.session())
        }
        assertTrue(fixture.calls.isEmpty())
    }

    @Test
    fun strongEtagAcceptsOnlyOneQuotedOpaqueValueAndPreservesExactBytes() {
        val exact = "\"A,*-_.~\""
        assertTrue(validVueltyCalendarEtag(exact))
        assertTrue(validVueltyCalendarEtag("\"\""))
        listOf("*", "W/\"weak\"", "\"a\",\"b\"", "unquoted", "\"a\nb\"", "\"a b\"", "\"a\"b\"").forEach {
            assertFalse(it, validVueltyCalendarEtag(it))
        }
        val receipt = GoogleCalendarBinding(GoogleCalendarConnectionCoordinator.accountKey(account), created, exact, 100L)
        assertEquals(exact, decodeGoogleCalendarBinding(encodeGoogleCalendarBinding(receipt)).etag)
    }

    @Test
    fun boundedReceiptCodecReadsLegacyAndRejectsPartialOrWrongType() {
        val key = GoogleCalendarConnectionCoordinator.accountKey(account)
        val old = JSONObject().put("version", 1).put("accountKey", key).put("calendarId", created)
        assertEquals(GoogleCalendarBinding(key, created), decodeGoogleCalendarBinding(old.toString()))
        val receipt = GoogleCalendarBinding(key, created, "\"etag\"", 100L)
        val encoded = encodeGoogleCalendarBinding(receipt)
        assertEquals(receipt, decodeGoogleCalendarBinding(encoded))
        assertFalse(encoded.contains(account))
        assertFalse(encoded.contains("fixture-token"))
        assertThrows(IllegalStateException::class.java) { decodeGoogleCalendarBinding(old.put("etag", "only").toString()) }
        assertThrows(IllegalStateException::class.java) { decodeGoogleCalendarBinding(old.put("verifiedAtEpochMillis", "100").toString()) }
        assertThrows(IllegalArgumentException::class.java) { GoogleCalendarBinding(key, null, "\"etag\"", 100L) }
        assertThrows(IllegalArgumentException::class.java) { GoogleCalendarBinding(key, created, "x".repeat(257), 100L) }
    }
    @Test fun retainedReconnectNeverCreatesAndCancellationPreservesOriginalReceipt(){
        val first=GoogleCalendarBinding(GoogleCalendarConnectionCoordinator.accountKey(account),created,"\"first\"",100L)
        val disk=Memory().apply{saved=first}
        val setup=GoogleCalendarConnectionCoordinator(disk)
        val fixture=Fixture(verified(etag="\"next\""),GoogleCalendarResponse(404),verified(etag="\"stale\""))
        val second=setup.reconnectRetained(account,first,fixture.session(),{true}) {200L}
        assertEquals(first.copy(etag="\"next\"",verifiedAtEpochMillis=200L),second)
        assertThrows(GoogleCalendarFailure::class.java){
            setup.reconnectRetained(account,second,fixture.session(),{true})
        }
        assertEquals(second,disk.saved)
        assertThrows(IllegalStateException::class.java){
            setup.reconnectRetained("wrong@example.invalid",second,fixture.session(),{true})
        }
        assertThrows(IllegalStateException::class.java){
            setup.reconnectRetained(account,first,fixture.session(),{true})
        }
        assertThrows(IllegalStateException::class.java){
            setup.reconnectRetained(account,second,fixture.session(),{false})
        }
        assertEquals(listOf(GoogleCalendarMethod.GET,GoogleCalendarMethod.GET),fixture.calls.map { it.method })
        assertEquals(second,disk.saved)
        var checks=0
        assertThrows(IllegalStateException::class.java){
            setup.reconnectRetained(account,second,fixture.session(),{++checks==1})
        }
        assertEquals(listOf(GoogleCalendarMethod.GET,GoogleCalendarMethod.GET,GoogleCalendarMethod.GET),fixture.calls.map { it.method })
        assertEquals(second,disk.saved)
    }
    @Test fun retainedLateRevocationBlocksDirectMirrorWire(){
        val prior=GoogleCalendarBinding(GoogleCalendarConnectionCoordinator.accountKey(account),created,"\"first\"",100L)
        val disk=Memory().apply{saved=prior}
        val setup=GoogleCalendarConnectionCoordinator(disk)
        val fixture=Fixture(verified(etag="\"next\""),verified())
        var active=true
        val session=VueltyGoogleCalendarSession.fromRetainedConsent(setOf(VUELTY_GOOGLE_CALENDAR_SCOPE),
            "fixture-token",{active},fixture)
        val receipt=setup.reconnectRetained(account,prior,session,{active}){200L}
        val binding=TripCalendarSyncBinding("fixture-trip",receipt.accountKey,created)
        val point=TripCalendarSyncEndpoint(java.time.LocalDate.of(2031,6,1),java.time.LocalTime.of(9,0),
            java.time.ZoneId.of("Europe/Athens"),java.time.ZoneOffset.ofHours(3))
        val event=TripCalendarSyncEvent(binding.tripUid,"fixture-event","Fixture",point,point.copy(time=java.time.LocalTime.of(10,0)),
            Category.SIGHTSEEING,"#086E66","","","","PLAN","CONFIRMED","ALL",true,1L,"",false,false)
        active=false
        assertThrows(IllegalStateException::class.java){
            session.mirrorRead(receipt,binding,event,TripCalendarCreateWire.readLabels(binding))
        }
        assertEquals(listOf(GoogleCalendarMethod.GET),fixture.calls.map{it.method})
        assertEquals(receipt,disk.saved)
    }

    @Test fun foregroundReadSessionCannotReserveCalendarCreationThroughEitherEntry(){
        for(withReceipt in listOf(false,true)){
            val disk=object:GoogleCalendarBindingStore{
                var saved:GoogleCalendarBinding?=null
                var saves=0
                override fun load()=saved
                override fun save(binding:GoogleCalendarBinding){saves++;saved=binding}
            }
            val setup=GoogleCalendarConnectionCoordinator(disk)
            val fixture=Fixture(calendar(created),verified())
            val read=VueltyGoogleCalendarSession.fromForegroundReadConsent(
                setOf(VUELTY_GOOGLE_CALENDAR_SCOPE),"fixture-token",{true},fixture)
            assertEquals(GoogleCalendarConnectionChoice.CREATE,setup.choice(account))
            assertThrows(IllegalStateException::class.java){
                if(withReceipt)setup.connectAfterApprovalWithReceipt(account,GoogleCalendarConnectionChoice.CREATE,read){100L}
                else setup.connectAfterApproval(account,GoogleCalendarConnectionChoice.CREATE,read)
            }
            assertEquals(0,disk.saves);assertNull(disk.load());assertTrue(fixture.calls.isEmpty())
            val reopened=GoogleCalendarConnectionCoordinator(disk)
            assertEquals(GoogleCalendarConnectionChoice.CREATE,reopened.choice(account))
            // The denial must not strand the legitimate fresh manual connection as uncertain.
            if(withReceipt){
                assertEquals(created,reopened.connectAfterApprovalWithReceipt(account,GoogleCalendarConnectionChoice.CREATE,fixture.session()){100L}.calendarId)
                assertEquals(listOf(GoogleCalendarMethod.POST,GoogleCalendarMethod.GET),fixture.calls.map{it.method})
            }else{
                reopened.connectAfterApproval(account,GoogleCalendarConnectionChoice.CREATE,fixture.session())
                assertEquals(listOf(GoogleCalendarMethod.POST),fixture.calls.map{it.method})
            }
            assertEquals(created,disk.load()?.calendarId)
        }
    }
}
