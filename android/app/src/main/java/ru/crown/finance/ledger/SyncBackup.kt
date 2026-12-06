package ru.crown.finance.ledger

import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.Instant
import java.util.UUID

private const val MAX_SYNC_ROWS = 100_000

internal data class SavedSyncPacket(val id: String, val data: ByteArray)

internal data class SavedSyncPending(
    val version: String, val entity: String, val hash: String, val packet: String, val reason: String,
)

internal data class SyncBackup(
    val origins: SyncOrigins,
    val packets: List<SavedSyncPacket>,
    val pending: List<SavedSyncPending>,
    val choices: Map<String, SyncChoice> = emptyMap(),
) {
    fun decisionSlots() = origins.versions.filterValues { it.version in choices }.keys

    fun validate(ledger: BackupLedger) {
        requireUuid(origins.family)
        require(origins.catalog.size <= MAX_SYNC_ROWS && origins.versions.size <= MAX_SYNC_ROWS)
        require(packets.size <= MAX_SYNC_ROWS && pending.size <= MAX_SYNC_ROWS)
        val catalog = buildSet {
            ledger.banks.forEach { add(CatalogKey(CatalogType.Bank, it.id)) }
            ledger.accounts.forEach { add(CatalogKey(CatalogType.Account, it.id)) }
            ledger.categories.forEach { add(CatalogKey(CatalogType.Category, it.id)) }
        }
        val revisions = assembleHistory(ledger.operations, ledger.revisions).associateBy(OperationHistory::id)
        val allIds = mutableSetOf<String>()
        for ((key, version) in origins.catalog) {
            require(key in catalog && allIds.add(version))
            requireUuid(version)
        }
        val operationVersions = origins.versions.entries.associate { (key, value) -> value.version to key }
        require(operationVersions.size == origins.versions.size)
        for ((key, value) in origins.versions) {
            val (entity, ordinal) = key
            requireUuid(value.version)
            require(allIds.add(value.version))
            val history = requireNotNull(revisions[entity])
            val revision = requireNotNull(history.revisions.getOrNull(ordinal))
            if (ordinal == 0) require(value.parent == null)
            else require(value.parent != null && operationVersions[value.parent] == (entity to ordinal - 1))
            require((revision.value.refundOf == null) == (value.refund == null))
            value.refund?.let { reference ->
                val source = requireNotNull(operationVersions[reference])
                require(source.first == revision.value.refundOf)
                val expense = revisions.getValue(source.first).revisions[source.second]
                require(!expense.cancelled && expense.value.kind == OperationKind.Expense)
                require(expense.value.fingerprint() == revision.value.refundVersion)
            }
        }
        require(choices.size <= MAX_SYNC_ROWS)
        for (item in choices.values) {
            requireUuid(item.first)
            requireUuid(item.second)
            val key = requireNotNull(operationVersions[item.revision])
            require(key.first == item.entity && item.includes(origins.versions.getValue(key).parent))
        }
        val packetKeys = packets.mapTo(mutableSetOf(), SavedSyncPacket::id)
        require(packetKeys.size == packets.size && packetKeys == pending.mapTo(mutableSetOf(), SavedSyncPending::packet))
        require(pending.map(SavedSyncPending::version).distinct().size == pending.size)
        val groups = pending.groupBy(SavedSyncPending::packet)
        for (packet in packets) {
            require(packet.id == syncHash(packet.data))
            val parsed = decodeSyncPacket(packet.data)
            require(parsed.book.sourceBook == origins.family)
            val index = parsed.book.versions.associateBy(CopyOperationVersion::version)
            for (record in groups.getValue(packet.id)) {
                val entry = requireNotNull(index[record.version])
                require(record.entity == entry.value.id && record.hash == entry.contentHash(parsed.choices[record.version]))
                require(record.reason in setOf("conflict", "closed", "dependency", "validation", "resolved"))
            }
        }
    }

    fun restore(db: SupportSQLiteDatabase) {
        db.prepareSyncOrigins(origins.family)
        db.saveCatalogOrigins(origins.catalog.map { (key, version) -> CopyCatalogVersion(key.type, key.id, version) })
        for ((key, origin) in origins.versions) {
            db.execSQL(
                """INSERT INTO lan_operation_origin
                    (source_version,source_parent,refund_version,recorded_at,entity_id,ordinal)
                    VALUES (?,?,?,?,?,?)""",
                arrayOf<Any?>(origin.version, null, null, origin.recordedAt?.toString().orEmpty(), key.first, key.second),
            )
        }
        for (origin in origins.versions.values) {
            db.execSQL(
                "UPDATE lan_operation_origin SET source_parent=?,refund_version=? WHERE source_version=?",
                arrayOf(origin.parent, origin.refund, origin.version),
            )
        }
        choices.values.forEach(db::saveSyncChoice)
        if (packets.isEmpty()) return
        db.prepareSyncInbox()
        for (packet in packets) db.execSQL("INSERT INTO lan_sync_packets VALUES (?,?)", arrayOf(packet.id, packet.data))
        for (row in pending) db.execSQL(
            "INSERT INTO lan_sync_pending VALUES (?,?,?,?,?)",
            arrayOf(row.version, row.entity, row.hash, row.packet, row.reason),
        )
    }

    fun clear() = packets.forEach { it.data.fill(0) }
}

internal fun SupportSQLiteDatabase.syncBackup(local: String): SyncBackup? {
    if (!hasSyncTable("lan_book_origin")) return null
    val origins = syncOrigins(local)
    val choices = syncChoices()
    if (!hasSyncTable("lan_sync_packets")) return SyncBackup(origins, emptyList(), emptyList(), choices)
    val packets = query("SELECT digest,payload FROM lan_sync_packets ORDER BY digest").use { rows ->
        buildList { while (rows.moveToNext()) add(SavedSyncPacket(rows.getString(0), rows.getBlob(1))) }
    }
    val pending = query("SELECT version,entity,content_hash,packet,reason FROM lan_sync_pending ORDER BY version").use { rows ->
        buildList {
            while (rows.moveToNext()) {
                add(SavedSyncPending(rows.getString(0), rows.getString(1), rows.getString(2), rows.getString(3), rows.getString(4)))
            }
        }
    }
    return SyncBackup(origins, packets, pending, choices)
}

internal fun DataOutputStream.writeSyncBackup(data: SyncBackup, withChoices: Boolean) {
    writeUTF(data.origins.family)
    writeInt(data.origins.catalog.size)
    for ((key, version) in data.origins.catalog) {
        writeUTF(key.type.wire)
        writeUTF(key.id)
        writeUTF(version)
    }
    writeInt(data.origins.versions.size)
    for ((key, value) in data.origins.versions) {
        writeUTF(key.first)
        writeInt(key.second)
        writeUTF(value.version)
        writeUTF(value.parent.orEmpty())
        writeUTF(value.refund.orEmpty())
        writeUTF(value.recordedAt?.toString().orEmpty())
    }
    writeInt(data.packets.size)
    for (packet in data.packets) {
        writeUTF(packet.id)
        writeInt(packet.data.size)
        write(packet.data)
    }
    writeInt(data.pending.size)
    for (row in data.pending) {
        writeUTF(row.version)
        writeUTF(row.entity)
        writeUTF(row.hash)
        writeUTF(row.packet)
        writeUTF(row.reason)
    }
    if (withChoices) {
        writeInt(data.choices.size)
        for (entry in data.choices.values) {
            writeUTF(entry.revision)
            writeUTF(entry.entity)
            writeUTF(entry.first)
            writeUTF(entry.second)
        }
    }
}

internal fun DataInputStream.readSyncBackup(withChoices: Boolean): SyncBackup {
    val family = readUTF()
    val catalog = buildMap {
        repeat(syncCount()) {
            val key = CatalogKey(CatalogType.fromWire(readUTF()), readUTF())
            require(put(key, readUTF()) == null)
        }
    }
    val versions = buildMap {
        repeat(syncCount()) {
            val key = readUTF() to readInt()
            val value = SyncVersionOrigin(
                readUTF(), readUTF().ifEmpty { null }, readUTF().ifEmpty { null },
                readUTF().takeIf(String::isNotEmpty)?.let(Instant::parse),
            )
            require(put(key, value) == null)
        }
    }
    val packets = List(syncCount()) {
        val id = readUTF()
        val size = readInt()
        require(size in 1..minOf(MAX_BOOK_COPY_BYTES, available()))
        SavedSyncPacket(id, ByteArray(size).also(::readFully))
    }
    val pending = List(syncCount()) {
        SavedSyncPending(readUTF(), readUTF(), readUTF(), readUTF(), readUTF())
    }
    val choices = if (!withChoices) emptyMap() else buildMap {
        repeat(syncCount()) {
            val item = SyncChoice(readUTF(), readUTF(), readUTF(), readUTF())
            require(put(item.revision, item) == null)
        }
    }
    return SyncBackup(SyncOrigins(family, catalog, versions), packets, pending, choices)
}

private fun DataInputStream.syncCount(): Int =
    readInt().also { require(it in 0..minOf(MAX_SYNC_ROWS, available())) }

private fun requireUuid(value: String) {
    require(UUID.fromString(value).toString() == value && value != UUID(0, 0).toString())
}
