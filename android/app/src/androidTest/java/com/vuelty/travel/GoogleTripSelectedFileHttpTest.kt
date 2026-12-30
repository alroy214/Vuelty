package com.vuelty.travel

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.net.URLDecoder
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Pure synthetic response fixtures on Android JsonReader. Never open network or OAuth. */
@RunWith(AndroidJUnit4::class)
class GoogleTripSelectedFileHttpTest {
    private val account="a".repeat(64)
    private val scopes=setOf(GoogleTripReadContract.SCOPE)
    private val token="fixture-token".toCharArray()
    private fun pick(mime:GoogleTripReadContract.Mime)=GoogleTripReadContract.Picked(account,"fixture-id",mime,"fixture-nonce")
    private fun metadata(mime:GoogleTripReadContract.Mime)=
        """{"id":"fixture-id","mimeType":"${mime.value}","version":"7","headRevisionId":"xyz","isAppAuthorized":true,"trashed":false,"size":"3"}"""
    private fun failed(action:()->Any?){assertTrue(runCatching(action).isFailure)}

    @Test fun exactMetadataAndBlobAreOnlySelectedGetRequests(){
        val mime=GoogleTripReadContract.Mime.CSV
        val urls=mutableListOf<String>()
        var retained:CharArray?=null
        val port=GoogleTripSelectedFileHttp.fixture(pick(mime),account,scopes,token){url,bearer,max,_->
            assertEquals("https",url.protocol);assertEquals("www.googleapis.com",url.host)
            assertEquals("/drive/v3/files/fixture-id",url.path)
            assertArrayEquals(token,bearer);retained=bearer
            val query=URLDecoder.decode(url.query,"UTF-8");urls+=query
            if(query.startsWith("fields=")){
                assertEquals(16_384,max)
                metadata(mime).toByteArray()
            }else{
                assertEquals(5_000_000,max)
                byteArrayOf(1,2,3)
            }
        }
        assertEquals("7",port.metadata().version)
        assertArrayEquals(byteArrayOf(1,2,3),port.openBlob().use { it.readBytes() })
        assertEquals("7",port.metadata().version)
        assertEquals(listOf(
            "fields=id,mimeType,version,headRevisionId,isAppAuthorized,trashed,size&supportsAllDrives=true",
            "alt=media&supportsAllDrives=true",
            "fields=id,mimeType,version,headRevisionId,isAppAuthorized,trashed,size&supportsAllDrives=true"
        ),urls)
        port.close()
        assertTrue(checkNotNull(retained).all { it=='\u0000' })
        failed {port.metadata()}
        assertEquals(3,urls.size)
    }

    @Test fun deniesWrongScopeAccountIdentityDuplicateAndOversizedMetadata(){
        val mime=GoogleTripReadContract.Mime.CSV
        var calls=0
        val get=GoogleTripSelectedFileHttp.Get { _,_,_,_->calls++;metadata(mime).toByteArray() }
        failed {GoogleTripSelectedFileHttp.fixture(pick(mime),account,setOf("https://www.googleapis.com/auth/drive"),token,get)}
        failed {GoogleTripSelectedFileHttp.fixture(pick(mime),"b".repeat(64),scopes,token,get)}
        assertEquals(0,calls)
        val original=metadata(mime)
        for(body in listOf(
            original.replace("fixture-id","foreign-id"),
            original.replace("\"isAppAuthorized\":true","\"isAppAuthorized\":false"),
            original.replace("\"trashed\":false","\"trashed\":true"),
            original.replace("\"version\":\"7\"","\"version\":\"7\",\"version\":\"8\""),
            original.replace("\"size\":\"3\"","\"size\":\"5000001\""),
            " ".repeat(16_385))){
            GoogleTripSelectedFileHttp.fixture(pick(mime),account,scopes,token){_,_,_,_->body.toByteArray()}.use { port->
                failed {port.metadata()}
            }
        }
    }

    private val names=listOf("Trip","Vuelty Sync","Stays","Budget","Checklist")
    private fun grid(name:String,value:String,startRow:Int=0)=
        """{"properties":{"title":"$name","sheetType":"GRID"},"data":[{"startRow":$startRow,"rowData":[{"values":[{"userEnteredValue":{"stringValue":"fixture"}}]},{"values":[{"userEnteredValue":$value}]}]}]}"""
    private fun sheetResponse(value:String,startRow:Int=0)=
        """{"spreadsheetId":"fixture-id","sheets":[${names.mapIndexed { index,name->grid(name,if(index==0)value else """{"stringValue":"synthetic"}""",if(index==0)startRow else 0) }.joinToString(",")}]}"""

    @Test fun readsOnlyFiveLiteralSheetsPreservesKindsAndRejectsInvalidShape(){
        val mime=GoogleTripReadContract.Mime.SHEET
        fun port(body:String)=GoogleTripSelectedFileHttp.fixture(pick(mime),account,scopes,token){url,_,max,_->
            assertEquals("sheets.googleapis.com",url.host)
            assertEquals("/v4/spreadsheets/fixture-id",url.path)
            assertEquals(5_000_000,max)
            val query=URLDecoder.decode(url.query,"UTF-8")
            assertEquals("fields=spreadsheetId,sheets(properties(title,sheetType),data(startRow,startColumn,rowData(values(userEnteredValue))))&"+
                names.joinToString("&"){ "ranges='$it'" },query)
            body.toByteArray()
        }
        port(sheetResponse("""{"numberValue":1.000e1}""")).use {
            val first=it.readOwnedGrid().first()
            assertEquals(GoogleTripReadContract.Cell.Number("10"),first.rows.single().single())
            failed {it.openBlob()}
        }
        port(sheetResponse("""{"stringValue":"9007199254740992"}""")).use {
            assertEquals(GoogleTripReadContract.Cell.Text("9007199254740992"),it.readOwnedGrid().first().rows.single().single())
        }
        port(sheetResponse("""{"formulaValue":"=1+1"}""")).use {
            assertEquals(GoogleTripReadContract.Cell.Formula,it.readOwnedGrid().first().rows.single().single())
        }
        for(body in listOf(
            sheetResponse("""{"numberValue":9007199254740992}"""),
            sheetResponse("""{"stringValue":"fixture"}""",startRow=1),
            sheetResponse("""{"numberValue":1,"stringValue":"fixture"}"""),
            sheetResponse("""{"stringValue":"fixture"}""").replace("Checklist","Unknown"),
            sheetResponse("""{"stringValue":"fixture"}""").replace("fixture-id","foreign-id"))){
            port(body).use {failed {it.readOwnedGrid()}}
        }
    }
}
