package ru.crown.finance.ledger

import androidx.sqlite.db.SupportSQLiteDatabase
import java.nio.ByteBuffer
import java.util.UUID

private val choiceMagic = "CROWN-LAN-CHOICE\u0001".toByteArray(Charsets.US_ASCII)
private val zeroUuid = UUID(0, 0)
private const val choiceBytes = 64

internal data class SyncChoice(
    val revision: String, val entity: String, val first: String, val second: String,
) {
    init {
        require(first < second && revision != first && revision != second)
    }

    fun includes(parent: String?) = parent == first || parent == second
}

internal data class SyncPacket(val book: BookCopy, val choices: Map<String, SyncChoice>)

internal fun decodeSyncPacket(payload: ByteArray): SyncPacket {
    require(payload.size in 1..MAX_BOOK_COPY_BYTES)
    if (payload.size < choiceMagic.size || !choiceMagic.indices.all { payload[it] == choiceMagic[it] }) {
        return SyncPacket(BookCopy.read(payload), emptyMap())
    }
    val buffer = ByteBuffer.wrap(payload)
    buffer.position(choiceMagic.size)
    require(buffer.remaining() >= 4)
    val count = buffer.int
    require(count in 1..100_000 && count * choiceBytes < buffer.remaining())
    val choices = buildMap {
        repeat(count) {
            val value = SyncChoice(buffer.uuid(), buffer.uuid(), buffer.uuid(), buffer.uuid())
            require(put(value.revision, value) == null)
        }
    }
    val base = ByteArray(buffer.remaining()).also(buffer::get)
    try {
        val copy = BookCopy.read(base, choices)
        require(copy.versions.mapTo(mutableSetOf(), CopyOperationVersion::version).containsAll(choices.keys))
        return SyncPacket(copy, choices)
    } finally {
        base.fill(0)
    }
}

internal fun encodeSyncPacket(data: ByteArray, choices: Map<String, SyncChoice>): ByteArray {
    if (choices.isEmpty()) return data
    require(choices.size <= 100_000)
    val size = choiceMagic.size + 4 + choices.size * choiceBytes + data.size
    require(size <= MAX_BOOK_COPY_BYTES) { "Пакет синхронизации превышает допустимый размер." }
    val buffer = ByteBuffer.allocate(size)
    buffer.put(choiceMagic)
    buffer.putInt(choices.size)
    for (choice in choices.values) {
        for (value in listOf(choice.revision, choice.entity, choice.first, choice.second)) {
            val id = UUID.fromString(value)
            buffer.putLong(id.mostSignificantBits).putLong(id.leastSignificantBits)
        }
    }
    return buffer.put(data).array()
}

internal fun SupportSQLiteDatabase.syncChoices(): Map<String, SyncChoice> {
    if (!hasSyncTable("lan_sync_choices")) return emptyMap()
    return query("SELECT revision,entity,first_parent,second_parent FROM lan_sync_choices").use { rows ->
        buildMap {
            while (rows.moveToNext()) {
                val item = SyncChoice(rows.getString(0), rows.getString(1), rows.getString(2), rows.getString(3))
                put(item.revision, item)
            }
        }
    }
}

internal fun SupportSQLiteDatabase.saveSyncChoice(choice: SyncChoice) {
    execSQL(
        """CREATE TABLE IF NOT EXISTS lan_sync_choices (
            revision TEXT PRIMARY KEY NOT NULL, entity TEXT NOT NULL,
            first_parent TEXT NOT NULL, second_parent TEXT NOT NULL
        )""",
    )
    execSQL("INSERT INTO lan_sync_choices VALUES (?,?,?,?)", arrayOf(choice.revision, choice.entity, choice.first, choice.second))
}

internal fun resolutionSlots(
    versions: List<CopyOperationVersion>, choices: Map<String, SyncChoice>,
): Set<Pair<String, Int>> {
    val number = mutableMapOf<String, Int>()
    return buildSet {
        for (entry in versions) {
            val ordinal = number.getOrDefault(entry.value.id, 0)
            number[entry.value.id] = ordinal + 1
            if (entry.version in choices) add(entry.value.id to ordinal)
        }
    }
}

private fun ByteBuffer.uuid(): String = UUID(long, long).also { require(it != zeroUuid) }.toString()
