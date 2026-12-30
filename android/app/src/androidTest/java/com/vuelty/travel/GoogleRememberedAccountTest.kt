package com.vuelty.travel

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GoogleRememberedAccountTest {
    private val account="fixture@example.invalid"
    private val binding=GoogleTripReadContract.Binding("a".repeat(64),"fixture-file",GoogleTripReadContract.Mime.CSV,
        "nonce","fixture-trip","1","revision","b".repeat(64))

    @Test fun encryptedRouteReopensOnlyExactIdentityAndForgetInvalidatesStaleEnrollment(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=File(context.cacheDir,"remembered-"+UUID.randomUUID()).apply{check(mkdir())}
        val key=SecretKeySpec(ByteArray(32){7},"AES")
        val route=GoogleRememberedRoute.drive(binding)
        try{
            val first=GoogleRememberedAccount.fixture(dir){key}
            val empty=first.beginExplicitEnrollment(route)
            assertNull(first.load(route))
            assertFalse(first.remember(route,empty,account){false})
            assertTrue(first.remember(route,empty,account){true})
            val encrypted=dir.listFiles()!!.single()
            val original=encrypted.readBytes()
            assertFalse(original.toString(Charsets.UTF_8).contains(account))
            val reopened=GoogleRememberedAccount.fixture(dir){key}
            val lease=checkNotNull(reopened.load(route))
            assertEquals(account,lease.account)
            assertTrue(reopened.current(route,lease))
            assertTrue(reopened.current(GoogleRememberedRoute.drive(binding.copy(version="2")),lease))
            val other=GoogleRememberedRoute.drive(binding.copy(tripUid="other-trip"))
            assertNull(reopened.load(other))
            File(dir,"google-route-${other.key}.bin").writeBytes(original)
            assertNull(reopened.load(other)) // transplanted ciphertext fails contextual AAD
            assertNull(GoogleRememberedAccount.fixture(dir){SecretKeySpec(ByteArray(32){9},"AES")}.load(route))
            val pending=reopened.beginExplicitEnrollment(route)
            assertTrue(reopened.forget(route));assertFalse(reopened.current(route,lease))
            assertFalse(first.remember(route,pending,account){true})
            assertNull(first.load(route))
            val next=first.beginExplicitEnrollment(route)
            assertTrue(first.remember(route,next,account){true})
            assertFalse(original.contentEquals(encrypted.readBytes()))
            encrypted.writeBytes(encrypted.readBytes().also { it[it.lastIndex]=(it.last().toInt() xor 1).toByte() })
            assertNull(reopened.load(route))
        }finally{dir.deleteRecursively()}
    }

    @Test fun actualAndroidKeyStoreReopensSyntheticCalendarRouteAndForgetLeavesReceipt(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val receipt=GoogleCalendarBinding(GoogleCalendarConnectionCoordinator.accountKey(account),
            "fixture-${UUID.randomUUID()}@group.calendar.google.com","\"calendar-etag\"",123L)
        val route=GoogleRememberedRoute.calendar(receipt)
        val a=GoogleRememberedAccount.forApp(context)
        try{
            assertNull(a.load(route))
            assertTrue(a.remember(route,a.beginExplicitEnrollment(route),account){true})
            val b=GoogleRememberedAccount.forApp(context)
            val lease=checkNotNull(b.load(route))
            assertEquals(account,lease.account)
            assertTrue(b.current(GoogleRememberedRoute.calendar(receipt.copy(etag="\"next\"",verifiedAtEpochMillis=456L)),lease))
            assertTrue(b.forget(route));assertNull(a.load(route))
            assertEquals(account,lease.account)
            assertNotNull(receipt.calendarId)
        }finally{a.forget(route)}
    }
    @Test fun failedForgetBlocksResumeAndSuccessfulKeyRetirementSurvivesFileFailure(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=File(context.cacheDir,"remembered-forget-"+UUID.randomUUID()).apply{check(mkdir())}
        val route=GoogleRememberedRoute.drive(binding.copy(selectionNonce="forget-"+UUID.randomUUID()))
        var key:javax.crypto.SecretKey?=SecretKeySpec(ByteArray(32){8},"AES")
        var permitKeyRetirement=false
        fun store()=GoogleRememberedAccount.fixtureRevocation(dir,{key},{
            if(permitKeyRetirement){key=null;true}else false
        },{false}) // synthetic durable file failure: old ciphertext remains unchanged
        try{
            val first=store()
            assertTrue(first.remember(route,first.beginExplicitEnrollment(route),account){true})
            val lease=checkNotNull(first.load(route))
            val old=dir.listFiles()!!.single().readBytes()
            assertFalse(first.forget(route))
            assertTrue(first.forgetPending(route))
            assertNull(store().load(route))
            assertFalse(first.current(route,lease))
            assertNull(first.whileCurrent(route,lease){error("must not run stale commit")})
            assertFalse(store().remember(route,store().beginExplicitEnrollment(route),account){true})
            assertArrayEquals(old,dir.listFiles()!!.single().readBytes())
            permitKeyRetirement=true
            assertTrue(first.forget(route))
            assertFalse(first.forgetPending(route))
            assertArrayEquals(old,dir.listFiles()!!.single().readBytes())
            assertNull(store().load(route)) // actual old ciphertext cannot be opened with retired key
        }finally{dir.deleteRecursively()}
    }
}
