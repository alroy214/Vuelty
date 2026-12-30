package com.vuelty.travel

import android.util.JsonReader
import android.util.JsonToken
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.math.BigDecimal
import java.net.Proxy
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/** Transport ONLY. No picker/OAuth implementation or persisted token.
 * Instantiate only after actual trusted Google Picker result yielded exactly this file and account,
 * exact granted scope and selection nonce. A pasted ID/SAF grant is not that evidence.
 * The caller must verify the picker receipt and determine supported MIME by scoped metadata;
 * this class does not create or infer that receipt. */
internal class GoogleTripSelectedFileHttp private constructor(
    override val picked: GoogleTripReadContract.Picked,
    override val accountKey: String,
    override val grantedScopes: Set<String>,
    token: CharArray,
    private val get: Get,
    private val continueRead: () -> Boolean = { true }
) : GoogleTripReadContract.SelectedFilePort {
    private val bearer=token.copyOf()
    @Volatile private var closed=false
    private val deadline=System.nanoTime()+60_000_000_000L
    init {
        require(accountKey==picked.accountKey&&Regex("[0-9a-f]{64}").matches(accountKey))
        require(grantedScopes==setOf(GoogleTripReadContract.SCOPE))
        require(Regex("[A-Za-z0-9_-]{1,200}").matches(picked.fileId))
        require(Regex("[A-Za-z0-9][A-Za-z0-9_.:@-]{0,127}").matches(picked.selectionNonce))
        require(bearer.size in 1..8192&&bearer.all { it in 'A'..'Z'||it in 'a'..'z'||
            it in '0'..'9'||it in "-._~+/=" })
    }
    internal fun interface Get {
        fun bytes(url:URL,bearer:CharArray,maxBytes:Int,deadline:Long):ByteArray
    }
    private fun q(value:String)=URLEncoder.encode(value,"UTF-8")
    private fun query(base:String,parameters:List<Pair<String,String>>)=
        URL(base+"?"+parameters.joinToString("&"){q(it.first)+"="+q(it.second)})
    private val drive get()="https://www.googleapis.com/drive/v3/files/"+picked.fileId
    private val sheets get()="https://sheets.googleapis.com/v4/spreadsheets/"+picked.fileId
    private fun request(url:URL,max:Int):ByteArray {
        check(!closed&&remaining(deadline)>0&&continueRead())
        // Injected only for no-network fixtures; production getter below enforces HTTPS and bounds.
        return get.bytes(url,bearer,max,deadline).also { require(it.size in 1..max);check(!closed&&remaining(deadline)>0&&continueRead()) }
    }
    override fun metadata():GoogleTripReadContract.Metadata {
        val bytes=request(query(drive,listOf("fields" to "id,mimeType,version,headRevisionId,isAppAuthorized,trashed,size",
            "supportsAllDrives" to "true")),16_384)
        return parse(bytes){ reader ->
            var id:String?=null;var mime:String?=null;var version:String?=null
            var head:String?=null;var authorized:Boolean?=null;var trashed:Boolean?=null;var size:Long?=null
            reader.objectFields { name ->
                when(name){
                    "id" -> id=reader.string(200)
                    "mimeType" -> mime=reader.string(160)
                    "version" -> version=reader.string(19)
                    "headRevisionId" -> head=reader.string(512)
                    "isAppAuthorized" -> authorized=reader.bool()
                    "trashed" -> trashed=reader.bool()
                    "size" -> size=reader.string(19).let { require(Regex("0|[1-9][0-9]{0,18}").matches(it));checkNotNull(it.toLongOrNull()) }
                    else -> error("Unexpected metadata field")
                }
            }
            require(id==picked.fileId&&mime==picked.mime.value)
            val v=checkNotNull(version);require(Regex("[1-9][0-9]{0,18}").matches(v)&&v.toLongOrNull()!=null)
            require(authorized==true&&trashed==false)
            val result=GoogleTripReadContract.Metadata(checkNotNull(id),picked.mime,v,head,true,false,size)
            if (picked.mime!=GoogleTripReadContract.Mime.SHEET) require(head!=null&&size!=null&&size!! in 1L..MAX.toLong())
            result
        }
    }
    override fun openBlob():InputStream {
        check(picked.mime!=GoogleTripReadContract.Mime.SHEET)
        return ByteArrayInputStream(request(query(drive,listOf("alt" to "media","supportsAllDrives" to "true")),MAX))
    }
    override fun readOwnedGrid():List<GoogleTripReadContract.Grid>{
        check(picked.mime==GoogleTripReadContract.Mime.SHEET)
        // Read the complete literal contents of the five named sheets, without arbitrary ranges,
        // truncation, formatting, effective values or formulas executed by this client.
        val params=listOf("fields" to
            "spreadsheetId,sheets(properties(title,sheetType),data(startRow,startColumn,rowData(values(userEnteredValue))))")+
            OWNED.map { "ranges" to "'"+it+"'" }
        return parse(request(query(sheets,params),MAX)){ reader ->
            var id:String?=null;var grids:List<GoogleTripReadContract.Grid>?=null
            reader.objectFields { name ->
                when(name){
                    "spreadsheetId" -> id=reader.string(200)
                    "sheets" -> grids=reader.array(OWNED.size){readSheet(reader)}
                    else -> error("Unexpected spreadsheet field")
                }
            }
            require(id==picked.fileId)
            checkNotNull(grids).also { require(it.size==OWNED.size&&it.map { grid->grid.name }.toSet()==OWNED.toSet()) }
        }
    }
    override fun close(){closed=true;bearer.fill('\u0000')}

    private fun readSheet(r:JsonReader):GoogleTripReadContract.Grid {
        var title:String?=null;var type:String?=null
        var blocks:List<List<List<GoogleTripReadContract.Cell>>>?=null
        r.objectFields { name ->
            when(name){
                "properties" -> r.objectFields { field ->
                    when(field){
                        "title" -> title=r.string(64)
                        "sheetType" -> type=r.string(32)
                        else -> error("Unexpected sheet property")
                    }
                }
                "data" -> blocks=r.array(1){readBlock(r)}
                else -> error("Unexpected sheet field")
            }
        }
        require(checkNotNull(title) in OWNED&&type=="GRID")
        val rows=checkNotNull(blocks).single()
        require(rows.isNotEmpty())
        val header=rows.first().dropLastWhile { it==GoogleTripReadContract.Cell.Blank }
        require(header.isNotEmpty()&&header.all { it is GoogleTripReadContract.Cell.Text })
        val data=rows.drop(1).dropLastWhile { row->row.all { it==GoogleTripReadContract.Cell.Blank } }
        val padded=data.map { row ->
            require(row.drop(header.size).all { it==GoogleTripReadContract.Cell.Blank })
            row.take(header.size)+List((header.size-row.size).coerceAtLeast(0)){GoogleTripReadContract.Cell.Blank}
        }
        return GoogleTripReadContract.Grid(checkNotNull(title),header,padded)
    }
    private fun readBlock(r:JsonReader):List<List<GoogleTripReadContract.Cell>>{
        var rows:List<List<GoogleTripReadContract.Cell>>?=null
        r.objectFields { key ->
            when(key){
                "startRow","startColumn" -> require(r.number()=="0")
                "rowData" -> rows=r.array(DriveTripSyncSchema.MAX_EVENTS+2){
                    var cells:List<GoogleTripReadContract.Cell>?=null
                    r.objectFields { field ->
                        require(field=="values")
                        cells=r.array(64){readCell(r)}
                    }
                    cells?:emptyList()
                }
                else -> error("Unexpected grid field")
            }
        }
        return checkNotNull(rows)
    }
    private fun readCell(r:JsonReader):GoogleTripReadContract.Cell {
        var cell:GoogleTripReadContract.Cell?=null
        r.objectFields { field ->
            require(field=="userEnteredValue")
            r.objectFields { kind ->
                require(cell==null)
                cell=when(kind){
                    "stringValue" -> GoogleTripReadContract.Cell.Text(r.string(8192))
                    "numberValue" -> GoogleTripReadContract.Cell.Number(canonicalNumber(r.number()))
                    "boolValue" -> GoogleTripReadContract.Cell.BooleanValue(r.bool())
                    "formulaValue" -> {r.string(8192);GoogleTripReadContract.Cell.Formula}
                    else -> error("Unsupported value kind")
                }
            }
        }
        return cell?:GoogleTripReadContract.Cell.Blank
    }

    companion object {
        private const val MAX=5_000_000
        private val OWNED=listOf("Trip","Vuelty Sync","Stays","Budget","Checklist")
        /** Only a genuinely provider-issued trusted selection may call this later. */
        fun fromProviderSelection(picked:GoogleTripReadContract.Picked,accountKey:String,
            scopes:Set<String>,accessToken:CharArray):GoogleTripReadContract.SelectedFilePort {
            require(picked.evidence==GoogleTripReadContract.SelectionEvidence.PICKER)
            return GoogleTripSelectedFileHttp(picked,accountKey,scopes.toSet(),accessToken,Get(::httpsGet))
        }
        /** Retained selection never fabricates a picker result; callers must verify current durable binding.
         * Fresh self/account proof is performed before constructing this exact file-only port. */
        internal fun fromRetainedBinding(prior:GoogleTripReadContract.Binding,accountKey:String,
            scopes:Set<String>,accessToken:CharArray,continueRead:()->Boolean):GoogleTripReadContract.SelectedFilePort {
            check(continueRead()&&prior.accountKey==accountKey)
            val picked=GoogleTripReadContract.Picked(accountKey,prior.fileId,prior.mime,prior.selectionNonce,
                GoogleTripReadContract.SelectionEvidence.RETAINED_BOUND)
            return GoogleTripSelectedFileHttp(picked,accountKey,scopes.toSet(),accessToken,Get(::httpsGet),continueRead)
        }
        internal fun fixture(picked:GoogleTripReadContract.Picked,accountKey:String,scopes:Set<String>,token:CharArray,get:Get)=
            GoogleTripSelectedFileHttp(picked,accountKey,scopes.toSet(),token,get)

        /** Provider self identity proof using the SAME drive.file access token.
         * A picker result alone carries no reliable account identity. Read only the requesting
         * user's own fields; raw identity is never returned, persisted or logged. */
        fun verifiedAccountKey(selectedAccount:String,scopes:Set<String>,token:CharArray):String=
            verifiedAccountKey(selectedAccount,scopes,token,Get(::httpsGet))

        internal fun verifiedAccountKey(selectedAccount:String,scopes:Set<String>,token:CharArray,get:Get):String{
            require(scopes==setOf(GoogleTripReadContract.SCOPE))
            require(selectedAccount.length in 1..320&&selectedAccount.none { it.isWhitespace()||it.isISOControl() })
            require(token.size in 1..8192&&token.all { it in 'A'..'Z'||it in 'a'..'z'||
                it in '0'..'9'||it in "-._~+/=" })
            val deadline=System.nanoTime()+20_000_000_000L
            val bytes=get.bytes(URL("https://www.googleapis.com/drive/v3/about?fields=user%28me%2CpermissionId%2CemailAddress%29"),
                token,4096,deadline)
            require(bytes.size in 1..4096&&remaining(deadline)>0)
            return parse(bytes){ reader ->
                var me:Boolean?=null;var id:String?=null;var email:String?=null
                reader.objectFields { field ->
                    require(field=="user")
                    reader.objectFields { key ->
                        when(key){
                            "me"->me=reader.bool()
                            "permissionId"->id=reader.string(512)
                            "emailAddress"->email=reader.string(320)
                            else->error("Unexpected self identity field")
                        }
                    }
                }
                require(me==true&&email==selectedAccount)
                val permissionId=checkNotNull(id)
                require(permissionId.isNotEmpty()&&permissionId.none { it.isWhitespace()||it.isISOControl() })
                MessageDigest.getInstance("SHA-256").digest(("vuelty-drive-permission-id/1:"+permissionId).toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(java.util.Locale.ROOT,it.toInt() and 255) }
            }
        }

        private fun remaining(deadline:Long)=((deadline-System.nanoTime())/1_000_000L).coerceIn(0L,10_000L).toInt()
        private fun httpsGet(url:URL,bearer:CharArray,maxBytes:Int,deadline:Long):ByteArray {
            require(url.protocol=="https"&&url.host in setOf("www.googleapis.com","sheets.googleapis.com")&&
                url.port==-1&&url.userInfo==null&&url.ref==null)
            val connection=url.openConnection(Proxy.NO_PROXY) as HttpsURLConnection
            try {
                connection.instanceFollowRedirects=false
                connection.requestMethod="GET"
                connection.doInput=true
                connection.doOutput=false
                connection.useCaches=false
                connection.connectTimeout=remaining(deadline).also { check(it>0) }
                connection.readTimeout=remaining(deadline).also { check(it>0) }
                connection.setRequestProperty("Authorization","Bearer "+String(bearer))
                connection.setRequestProperty("Accept-Encoding","identity")
                // Default Android platform certificate and hostname checks only.
                val code=connection.responseCode
                if(code!=200)throw IOException(when(code){
                    401,403->"GOOGLE_AUTHORIZATION_REQUIRED"
                    429->"GOOGLE_RATE_LIMITED"
                    else->"GOOGLE_READ_REFUSED"
                })
                val contentEncoding=connection.getHeaderField("Content-Encoding")
                require(contentEncoding==null||contentEncoding.equals("identity",ignoreCase=true))
                val length=connection.getHeaderField("Content-Length")
                if(length!=null)require(length.toLongOrNull()?.let { it in 1L..maxBytes.toLong() }==true)
                return connection.inputStream.use { input ->
                    val bytes=ByteArrayOutputStream();val buffer=ByteArray(8192)
                    while(true){
                        connection.readTimeout=remaining(deadline).also { check(it>0) }
                        val count=input.read(buffer)
                        check(remaining(deadline)>0)
                        if(count<0)break
                        require(count>0&&bytes.size()+count<=maxBytes)
                        bytes.write(buffer,0,count)
                    }
                    bytes.toByteArray().also { require(it.isNotEmpty()&&(length==null||length.toLongOrNull()==it.size.toLong())) }
                }
            } catch(e:Exception) {
                // No URL, account, provider body, exception text or credentials escape this edge.
                throw IOException(when(e.message){
                    "GOOGLE_AUTHORIZATION_REQUIRED"->"GOOGLE_AUTHORIZATION_REQUIRED"
                    "GOOGLE_RATE_LIMITED"->"GOOGLE_RATE_LIMITED"
                    else->"GOOGLE_READ_FAILED"
                })
            } finally {connection.disconnect()}
        }
        private fun canonicalNumber(raw:String):String {
            require(raw.length<=40&&Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]{1,3})?").matches(raw))
            val n=BigDecimal(raw).stripTrailingZeros()
            require(n.abs()<=BigDecimal("9007199254740991")&&n.scale()<=6)
            return n.toPlainString()
        }
        private fun JsonReader.objectFields(read:(String)->Unit){
            beginObject();val seen=HashSet<String>()
            while(hasNext()){val key=nextName();require(key.length<=64&&seen.add(key));read(key)}
            endObject()
        }
        private fun <T> JsonReader.array(max:Int,read:()->T):List<T>{
            beginArray();val values=ArrayList<T>()
            while(hasNext()){require(values.size<max);values.add(read())}
            endArray();return values
        }
        private fun JsonReader.string(max:Int):String {
            require(peek()==JsonToken.STRING);return nextString().also { require(it.length<=max) }
        }
        private fun JsonReader.number():String {require(peek()==JsonToken.NUMBER);return nextString()}
        private fun JsonReader.bool():Boolean {require(peek()==JsonToken.BOOLEAN);return nextBoolean()}
        private fun <T> parse(bytes:ByteArray,read:(JsonReader)->T):T=
            JsonReader(StringReader(bytes.decodeToString(throwOnInvalidSequence=true))).use { reader ->
                reader.isLenient=false
                read(reader).also { require(reader.peek()==JsonToken.END_DOCUMENT) }
            }
    }
}
