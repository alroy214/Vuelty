package com.vuelty.travel

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.UUID

internal data class ItineraryTripLanguageChoice(val original: ItineraryLanguage? = null, val target: ItineraryLanguage? = null)
private fun languageHash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }

/** An atomic bounded local cache, separate from canonical Room, synced data, and historic exports. */
internal class PrivateItineraryLanguageStore(private val directory: File) : ItineraryTranslationCache {
    companion object { private val lock = Any(); private const val MAX_BYTES = 4_000_000L }
    private fun file(name: String): File {
        require(!Files.isSymbolicLink(directory.toPath()))
        val value = File(directory, name)
        require(!Files.isSymbolicLink(value.toPath()) && value.canonicalFile.parentFile == directory.canonicalFile)
        return value
    }
    private fun <T> read(name: String, parse: (DataInputStream) -> T): T? = synchronized(lock) {
        runCatching {
            val f = file(name)
            if (!f.isFile || f.length() !in 1..MAX_BYTES) return@runCatching null
            DataInputStream(f.inputStream().buffered()).use { input ->
                require(input.readInt() == 1)
                val result = parse(input)
                require(input.read() == -1)
                result
            }
        }.getOrNull()
    }
    private fun write(name: String, emit: (DataOutputStream) -> Unit) = synchronized(lock) {
        val target = file(name)
        Files.createDirectories(directory.toPath())
        require(!Files.isSymbolicLink(directory.toPath()))
        val tmp = Files.createTempFile(directory.toPath(), "language-", ".pending")
        try {
            DataOutputStream(Files.newOutputStream(tmp).buffered()).use { output ->
                output.writeInt(1); emit(output)
            }
            require(Files.size(tmp) in 1..MAX_BYTES)
            Files.move(tmp, target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { Files.deleteIfExists(tmp) }
    }
    private fun tripChoiceName(tripUid: String) = "choice-" + languageHash(tripUid)
    private fun cacheName(tripUid: String, target: ItineraryLanguage) = "view-" + languageHash(tripUid) + "-" + target.tag
    private fun DataInputStream.languageOrNull(): ItineraryLanguage? = readUTF().let { if (it.isEmpty()) null else requireNotNull(ItineraryLanguage.fromTag(it)) }
    fun choice(tripUid: String): ItineraryTripLanguageChoice = read(tripChoiceName(tripUid)) {
        require(it.readUTF() == tripUid)
        ItineraryTripLanguageChoice(it.languageOrNull(), it.languageOrNull())
    } ?: ItineraryTripLanguageChoice()
    fun saveChoice(tripUid: String, choice: ItineraryTripLanguageChoice) {
        require(tripUid.isNotBlank() && tripUid.length <= 512)
        write(tripChoiceName(tripUid)) { out ->
            out.writeUTF(tripUid); out.writeUTF(choice.original?.tag.orEmpty()); out.writeUTF(choice.target?.tag.orEmpty())
        }
    }
    /** Local Android-installation scope, not an invented Google login. Called only on explicit opening. */
    fun localOwnerOnOpen(): String = synchronized(lock) {
        val existing = read("owner") { UUID.fromString(it.readUTF()).toString() }
        if (existing != null) return@synchronized existing
        UUID.randomUUID().toString().also { owner -> write("owner") { it.writeUTF(owner) } }
    }
    fun currentOwner(): String? = read("owner") { UUID.fromString(it.readUTF()).toString() }
    fun consent(owner: String): ItineraryMlKitConsent? = read("consent") {
        val record = ItineraryMlKitConsent(it.readUTF(), it.readInt(), it.readBoolean())
        require(record.ownerKey == owner && currentOwner() == owner)
        record
    }
    fun saveConsent(owner: String, enabled: Boolean) {
        require(currentOwner() == owner)
        write("consent") { it.writeUTF(owner); it.writeInt(ITINERARY_MLKIT_DISCLOSURE_VERSION); it.writeBoolean(enabled) }
    }
    private fun cached(tripUid: String, target: ItineraryLanguage): ItineraryTranslation? = read(cacheName(tripUid, target)) { input ->
        val key = ItinerarySourceKey(input.readUTF(), input.readLong(), input.readUTF())
        require(key.tripUid == tripUid && input.readUTF() == target.tag)
        val count = input.readInt(); require(count in 1..2000)
        val prose = linkedMapOf<ItineraryTextId, String>()
        repeat(count) {
            val id = ItineraryTextId(input.readUTF(), input.readUTF(), input.readInt())
            val value = input.readUTF()
            require(id.eventUid.length <= 512 && id.field.length <= 128 && value.isNotBlank() && value.length <= 16384 && '\u0000' !in value)
            require(prose.put(id, value) == null)
        }
        require(prose.values.sumOf { it.length } <= 800000)
        ItineraryTranslation(ItineraryLanguageKey(key, target), prose.toMap())
    }
    override fun exact(key: ItineraryLanguageKey): ItineraryTranslation? = cached(key.source.tripUid, key.target)?.takeIf { it.key == key }
    override fun hasEarlier(source: ItinerarySourceKey, target: ItineraryLanguage): Boolean = cached(source.tripUid, target)?.key?.source?.let { it != source } == true
    override fun store(value: ItineraryTranslation) {
        require(value.key.source.tripUid.length <= 512 && value.prose.size in 1..2000 && value.prose.values.sumOf { it.length } <= 800000)
        require(value.prose.all { (id, text) -> id.eventUid.length <= 512 && id.field.length <= 128 && text.isNotBlank() && text.length <= 16384 && '\u0000' !in text })
        val key = value.key.source
        write(cacheName(key.tripUid, value.key.target)) { out ->
            out.writeUTF(key.tripUid); out.writeLong(key.revision); out.writeUTF(key.digest); out.writeUTF(value.key.target.tag); out.writeInt(value.prose.size)
            value.prose.entries.sortedWith(compareBy({ it.key.eventUid }, { it.key.field }, { it.key.part })).forEach { (id, text) ->
                out.writeUTF(id.eventUid); out.writeUTF(id.field); out.writeInt(id.part); out.writeUTF(text)
            }
        }
    }
}

/** Restrictive first release: exact generic activity phrases only. Unknown/free-form titles, locations and notes are literal.
 * No guess based on language of app, city, title capitalization or model inference. Explicit source language is independent of UI.
 */
private val reviewedGenericTitles = mapOf(
    ItineraryLanguage.ENGLISH to setOf("Check-in", "Check-out", "Breakfast", "Lunch", "Dinner", "Free time", "Rest", "Break", "Checkout"),
    ItineraryLanguage.HEBREW to setOf("ארוחת בוקר", "ארוחת צהריים", "ארוחת ערב", "זמן חופשי", "מנוחה", "הפסקה"),
    ItineraryLanguage.SPANISH to setOf("Desayuno", "Almuerzo", "Comida", "Cena", "Tiempo libre", "Descanso", "Pausa"),
)
internal fun itineraryTitleParts(event: Event, original: ItineraryLanguage?): List<ItineraryTextPart> =
    if (original != null && event.title in reviewedGenericTitles.getValue(original) && !event.locked)
        listOf(ItineraryTextPart.ReviewedProse(ItineraryTextId(event.id, "title", 0), event.title))
    else listOf(ItineraryTextPart.Literal(event.title))

/** Bind all observed canonical fields plus exact source-language choice/policy. No user content leaves the device. */
internal fun itinerarySourceForSnapshot(snapshot: TripTimelineSnapshot, original: ItineraryLanguage?): ItineraryLanguageSource {
    val hash = MessageDigest.getInstance("SHA-256")
    fun put(value: String?) {
        if (value == null) { hash.update(ByteBuffer.allocate(4).putInt(-1).array()); return }
        val bytes = value.toByteArray(Charsets.UTF_8)
        hash.update(ByteBuffer.allocate(4).putInt(bytes.size).array()); hash.update(bytes)
    }
    val trip = snapshot.trip
    listOf("itinerary-reviewed-prose-v1", original?.tag, trip.id, snapshot.revision.toString(), trip.title,
        trip.destinations, trip.start.toString(), trip.end.toString(), trip.travelers.toString(), trip.budget,
        trip.currency, trip.interests, trip.pace, trip.demo.toString()).forEach(::put)
    require(snapshot.entries.map { it.event.id }.toSet().size == snapshot.entries.size)
    val fragments = mutableListOf<ItineraryTextPart.ReviewedProse>()
    for (entry in snapshot.entries.sortedBy { it.event.id }) {
        val e = entry.event
        listOf(e.id, e.title, e.date.toString(), e.start.toString(), e.end?.toString(), e.category.name,
            e.location, e.notes, e.locked.toString()).forEach(::put)
        put(when (val timing = entry.timing) {
            TravelIntervalStorage.Read.Invalid -> "invalid"
            TravelIntervalStorage.Read.Legacy -> "legacy"
            is TravelIntervalStorage.Read.Resolved -> TravelIntervalStorage.encode(timing.interval)
        })
        itineraryTitleParts(e, original).filterIsInstance<ItineraryTextPart.ReviewedProse>().forEach(fragments::add)
    }
    val digest = hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    return ItineraryLanguageSource(ItinerarySourceKey(trip.id, snapshot.revision, digest), original, fragments)
}
