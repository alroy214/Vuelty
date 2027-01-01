package com.vuelty.travel

import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/** Untrusted candidate discovery only: never downloads or installs an APK. */
internal object VueltyNormalAtomCandidates {
    const val endpoint = "https://github.com/alroy214/Vuelty/releases.atom"
    private const val repo = "https://github.com/alroy214/Vuelty/releases"
    private const val atom = "http://www.w3.org/2005/Atom"
    private const val feedId = "tag:github.com,2008:" + repo
    private const val entryId = "tag:github.com,2008:Repository/1489374075/"
    private const val maxBytes = 64 * 1024
    private val normalTag = Regex("main-preview-([1-9][0-9]{0,8})")
    private val title = Regex("""Vuelty Preview ((?:0|[1-9][0-9]{0,5})\.(?:0|[1-9][0-9]{0,5})\.(?:0|[1-9][0-9]{0,5})) \(([1-9][0-9]{0,8}), normal\)""")

    /* Feed(null): valid feed, no newer Normal build. A null Feed: invalid or inconclusive. */ data class Feed(val candidate: Candidate?); data class Candidate(val build: Long, val version: String) {
        val tag get() = "main-preview-" + build
        val apkName get() = "Vuelty-Preview-v" + version + "-build-" + build + ".apk"
        val assetRoot get() = repo + "/download/" + tag + "/"
    }

    /** Exact public URL, one request, no redirects or credentials; fail closed. */
    fun fetch(installedBuild: Long, stillEligible: () -> Boolean): Feed? {
        if (!stillEligible()) return null
        val conn = URI.create(endpoint).toURL().openConnection() as HttpsURLConnection
        val deadline = System.nanoTime() + 15_000_000_000L
        try {
            conn.requestMethod = "GET"
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = 5_000
            conn.readTimeout = 5_000
            conn.setRequestProperty("Accept", "application/atom+xml")
            conn.setRequestProperty("Accept-Encoding", "identity")
            if (conn.responseCode != 200 || conn.contentType?.substringBefore(';')?.trim() != "application/atom+xml") return null
            if (conn.getHeaderField("Content-Encoding")?.equals("identity", ignoreCase = true) == false) return null
            val length = conn.getHeaderField("Content-Length")
            if (length != null && (length.toIntOrNull() ?: -1) !in 1..maxBytes) return null
            val bytes = ByteArrayOutputStream()
            conn.inputStream.use { stream ->
                val chunk = ByteArray(4096)
                while (true) {
                    if (!stillEligible() || System.nanoTime() >= deadline) return null
                    val count = stream.read(chunk)
                    if (count < 0) break
                    if (count == 0 || bytes.size() + count > maxBytes) return null
                    bytes.write(chunk, 0, count)
                }
            }
            if (!stillEligible() || System.nanoTime() >= deadline) return null
            if (length != null && length.toIntOrNull() != bytes.size()) return null
            return parse(installedBuild, bytes.toByteArray())
        } finally { conn.disconnect() }
    }

    internal fun parse(installedBuild: Long, payload: ByteArray): Feed? {
        if (installedBuild !in 1L..999_999_999L || payload.size !in 1..maxBytes) return null
        return try {
            val xml = payload.decodeToString(throwOnInvalidSequence = true)
            // UTF-8 character input only; no XML declarations of DTDs/entities, CDATA or comments.
            if ("<!" in xml) return null
            val handler = Handler(installedBuild)
            val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
            val reader = factory.newSAXParser().xmlReader
            reader.contentHandler = handler
            reader.entityResolver = handler
            reader.errorHandler = handler
            reader.parse(InputSource(StringReader(xml)))
            handler.result()
        } catch (_: Exception) { null }
    }

    private class Handler(private val installedBuild: Long) : DefaultHandler() {
        private var depth = 0
        private var elements = 0
        private var entries = 0
        private var inEntry = false
        private var feedIdentity: String? = null
        private var self = false
        private var alternate = false
        private var id: String? = null
        private var heading: String? = null
        private var link: String? = null
        private var field: String? = null
        private val text = StringBuilder()
        private val seen = mutableSetOf<Long>()
        private val candidates = mutableListOf<Candidate>(); private var sawNormal = false
        override fun resolveEntity(publicId: String?, systemId: String?): InputSource = throw SAXException("External entity")
        override fun error(e: org.xml.sax.SAXParseException) { throw e }
        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
            if (++depth > 16 || ++elements > 1000 || attributes.length > 16 || field != null) throw SAXException("Atom bounds")
            if (depth == 1 && (uri != atom || localName != "feed")) throw SAXException("Atom root")
            if (uri != atom) return
            if (depth == 2 && localName == "entry") {
                if (++entries > 20) throw SAXException("Atom entries")
                inEntry = true; id = null; heading = null; link = null
            }
            if (depth == 2 && localName == "id" || depth == 3 && inEntry && localName in setOf("id", "title")) {
                field = localName; text.setLength(0)
            }
            if (localName == "link") {
                val rel = attributes.getValue("rel")
                val href = attributes.getValue("href")
                val type = attributes.getValue("type")
                if (depth == 2 && rel == "self") {
                    if (self || href != endpoint || type != "application/atom+xml") throw SAXException("Atom self")
                    self = true
                } else if (depth == 2 && rel == "alternate") {
                    if (alternate || href != repo || type != "text/html") throw SAXException("Atom alternate")
                    alternate = true
                } else if (depth == 3 && inEntry && rel == "alternate") {
                    if (link != null || href == null || type != "text/html") throw SAXException("Atom candidate link")
                    link = href
                }
            }
        }
        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (field == null) return
            if (text.length + length > 512) throw SAXException("Atom text")
            text.append(ch, start, length)
        }
        override fun endElement(uri: String, localName: String, qName: String) {
            if (uri == atom && field == localName) {
                val value = text.toString()
                if (depth == 2) {
                    if (feedIdentity != null) throw SAXException("Duplicate feed id")
                    feedIdentity = value
                } else if (localName == "id") {
                    if (id != null) throw SAXException("Duplicate entry id")
                    id = value
                } else {
                    if (heading != null) throw SAXException("Duplicate title")
                    heading = value
                }
                field = null
            }
            if (uri == atom && depth == 2 && localName == "entry") {
                inEntry = false
                val prefix = repo + "/tag/"
                val value = link ?: throw SAXException("Missing link")
                if (!value.startsWith(prefix)) throw SAXException("Wrong repository")
                val tag = value.removePrefix(prefix)
                if (id != entryId + tag) throw SAXException("Entry identity")
                val match = normalTag.matchEntire(tag)
                if (match != null) {                    sawNormal = true
                    val build = match.groupValues[1].toLong()
                    val parsedTitle = title.matchEntire(heading ?: "") ?: throw SAXException("Normal title")
                    if (parsedTitle.groupValues[2].toLong() != build || !seen.add(build)) throw SAXException("Normal mismatch")
                    if (build > installedBuild) candidates += Candidate(build, parsedTitle.groupValues[1])
                }
            }
            depth--
        }
        fun result(): Feed? = if (depth == 0 && self && alternate && feedIdentity == feedId && entries > 0) candidates.maxByOrNull { it.build }.let { if (it != null || sawNormal) Feed(it) else null } else null
    }
}
