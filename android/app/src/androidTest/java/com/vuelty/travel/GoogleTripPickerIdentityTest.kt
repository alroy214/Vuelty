package com.vuelty.travel

import android.accounts.Account
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import java.net.URLDecoder
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** No actual Google SDK authorize or network: inspect built request and synthetic self proof. */
@RunWith(AndroidJUnit4::class)
class GoogleTripPickerIdentityTest {
    private val scopes=setOf(GoogleTripReadContract.SCOPE)
    private val email="fixture@example.invalid"
    private val token="fixture-token".toCharArray()
    private fun failed(action:()->Any?){assertTrue(runCatching(action).isFailure)}

    @Test fun requestUsesOnlyDriveFileAndConsentNotSelectAccount(){
        val pending=GoogleTripPickerAuthorization.begin(Account(email,"com.google"),GoogleTripReadContract.Mime.SHEET)
        val request=pending.request()
        assertEquals(listOf(GoogleTripReadContract.SCOPE),request.requestedScopes.map { it.scopeUri })
        assertEquals(AuthorizationRequest.Prompt.CONSENT,request.prompt)
        failed {pending.request()}
        pending.cancel()
        failed {pending.request()}
        failed {GoogleTripPickerAuthorization.begin(Account(email,"not-google"),GoogleTripReadContract.Mime.SHEET)}
    }

    @Test fun exactSingleIdAndPriorIdentityAndNoInputGuess(){
        val prior=GoogleTripReadContract.Binding("a".repeat(64),"expected",GoogleTripReadContract.Mime.SHEET,
            "nonce","trip","1",null,"b".repeat(64))
        assertEquals("expected",GoogleTripPickerAuthorization.selectedSingleId("expected",prior))
        for(id in listOf(null,"","expected,another","foreign"," expected","https://file.invalid/expected"))
            failed {GoogleTripPickerAuthorization.selectedSingleId(id,prior)}
        failed {GoogleTripPickerAuthorization.begin(Account(email,"com.google"),GoogleTripReadContract.Mime.CSV,prior)}
    }

    @Test fun sameScopeSelfProofBindsActualIdentityNotAccountLabel(){
        val valid="""{"user":{"me":true,"permissionId":"fixture-user-id","emailAddress":"$email"}}"""
        fun key(body:String,account:String=email,granted:Set<String> = scopes)=
            GoogleTripSelectedFileHttp.verifiedAccountKey(account,granted,token){url,received,max,_->
                assertEquals("https",url.protocol)
                assertEquals("www.googleapis.com",url.host)
                assertEquals("/drive/v3/about",url.path)
                assertEquals("fields=user(me,permissionId,emailAddress)",URLDecoder.decode(url.query,"UTF-8"))
                assertArrayEquals(token,received)
                assertEquals(4096,max)
                body.toByteArray()
            }
        val first=key(valid)
        assertTrue(Regex("[0-9a-f]{64}").matches(first))
        assertEquals(first,key(valid))
        assertNotEquals(first,key(valid.replace("fixture-user-id","different-user-id")))
        for(body in listOf(valid.replace(email,"other@example.invalid"),
            valid.replace("\"me\":true","\"me\":false"),
            valid.replace(",\"emailAddress\":\"$email\"",""),
            valid.replace("\"permissionId\":\"fixture-user-id\"","\"permissionId\":\"fixture-user-id\",\"permissionId\":\"duplicate\"")))
            failed {key(body)}
        failed {key(valid,granted=scopes+"https://www.googleapis.com/auth/calendar.app.created")}
    }
    @Test fun retainedAuthorizationUsesOriginalAccountExactScopeAndNoPickerConsentPrompt(){
        val prior=GoogleTripReadContract.Binding("a".repeat(64),"expected",GoogleTripReadContract.Mime.SHEET,
            "nonce","trip","1",null,"b".repeat(64))
        val pending=GoogleTripPickerAuthorization.beginRetained(Account(email,"com.google"),prior){true}
        val request=pending.request()
        assertEquals(Account(email,"com.google"),request.account)
        assertEquals(listOf(GoogleTripReadContract.SCOPE),request.requestedScopes.map{it.scopeUri})
        assertNotEquals(AuthorizationRequest.Prompt.CONSENT,request.prompt)
        assertNotEquals(AuthorizationRequest.Prompt.SELECT_ACCOUNT,request.prompt)
        failed{pending.request()}
    }
}
