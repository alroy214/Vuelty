package com.vuelty.travel

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit

internal data class BackupEventV1(
    val fileId: Int, val title: String, val date: LocalDate, val start: LocalTime,
    val end: LocalTime?, val category: Category, val timing: TravelInterval?,
)

internal data class TripBackupV1(
    val title: String, val destinations: String, val start: LocalDate, val end: LocalDate,
    val events: List<BackupEventV1>,
)

internal object TripBackupCodec {
    const val MAX_BYTES = 512 * 1024
    private const val MAX_EVENTS = 500
    private const val MAGIC = "VUELTY-TRIP"
    private const val VERSION = 1

    fun encode(backup: TripBackupV1): ByteArray {
        validate(backup)
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { out ->
            out.writeUTF(MAGIC)
            out.writeInt(VERSION)
            out.writeUTF(backup.title)
            out.writeUTF(backup.destinations)
            out.writeUTF(backup.start.toString())
            out.writeUTF(backup.end.toString())
            out.writeInt(backup.events.size)
            for (event in backup.events) {
                out.writeInt(event.fileId)
                out.writeUTF(event.title)
                out.writeUTF(event.date.toString())
                out.writeUTF(event.start.toString())
                out.writeUTF(event.end?.toString().orEmpty())
                out.writeUTF(event.category.name)
                out.writeUTF(event.timing?.let(TravelIntervalStorage::encode).orEmpty())
                require(buffer.size() <= MAX_BYTES)
            }
        }
        return buffer.toByteArray()
    }

    fun decode(source: InputStream): TripBackupV1 {
        val buffer = ByteArrayOutputStream()
        val bytes = ByteArray(8192)
        while (true) {
            val count = source.read(bytes)
            if (count == -1) break
            require(count > 0 && buffer.size() + count <= MAX_BYTES)
            buffer.write(bytes, 0, count)
        }
        return DataInputStream(ByteArrayInputStream(buffer.toByteArray())).use { input ->
            require(input.readUTF() == MAGIC && input.readInt() == VERSION)
            val title = input.readUTF()
            val destinations = input.readUTF()
            val start = LocalDate.parse(input.readUTF())
            val end = LocalDate.parse(input.readUTF())
            val count = input.readInt()
            require(count in 0..MAX_EVENTS)
            val records = List(count) {
                val fileId = input.readInt()
                val label = input.readUTF()
                val date = LocalDate.parse(input.readUTF())
                val localStart = LocalTime.parse(input.readUTF())
                val localEnd = input.readUTF().takeIf { it.isNotEmpty() }?.let(LocalTime::parse)
                val category = Category.valueOf(input.readUTF())
                val timing = input.readUTF().takeIf { it.isNotEmpty() }?.let {
                    (TravelIntervalStorage.decode(it) as? TravelIntervalStorage.Read.Resolved)?.interval
                        ?: throw IllegalArgumentException("Invalid backup timing")
                }
                BackupEventV1(fileId, label, date, localStart, localEnd, category, timing)
            }
            require(input.read() == -1)
            TripBackupV1(title, destinations, start, end, records).also(::validate)
        }
    }

    private fun validate(value: TripBackupV1) {
        require(value.title.isNotBlank() && value.title.length <= 256)
        require(value.destinations.isNotBlank() && value.destinations.length <= 512)
        require(value.start.year in 1..9999 && value.end.year in 1..9999 &&
            ChronoUnit.DAYS.between(value.start, value.end) in 0..3660)
        require(value.events.size <= MAX_EVENTS)
        require(value.events.map { it.fileId }.toSet() == value.events.indices.toSet())
        for (event in value.events) {
            require(event.title.isNotBlank() && event.title.length <= 512 && event.date in value.start..value.end)
            val timing = event.timing
            if (timing != null) {
                require(timing.start.localTime == event.date.atTime(event.start))
                require(event.end == null || timing.end.localTime.toLocalTime() == event.end)
                require(timing.end.localTime.toLocalDate() in value.start.minusDays(1)..value.end.plusDays(1))
            }
        }
    }
}
