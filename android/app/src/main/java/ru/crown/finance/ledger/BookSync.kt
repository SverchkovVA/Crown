package ru.crown.finance.ledger

import androidx.sqlite.db.SupportSQLiteDatabase
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth

internal data class SyncVersionOrigin(
    val version: String, val parent: String?, val refund: String?, val recordedAt: Instant?,
)

internal data class SyncOrigins(
    val family: String,
    val catalog: Map<CatalogKey, String> = emptyMap(),
    val versions: Map<Pair<String, Int>, SyncVersionOrigin> = emptyMap(),
)

internal data class SyncOutcome(val applied: Int, val known: Int, val waiting: Map<String, Int>) {
    fun message(): String {
        val reasons = mapOf(
            "conflict" to "конфликты версий", "closed" to "закрытые периоды",
            "dependency" to "ожидание связанных версий", "validation" to "ограничения журнала",
        )
        val summary = "Принято версий: $applied. Уже есть: $known."
        if (waiting.isEmpty()) return summary
        return "$summary Ожидают решения: " +
            waiting.entries.joinToString { (key, value) -> reasons.getValue(key) + " · $value" } + "."
    }
}

internal fun SupportSQLiteDatabase.hasSyncTable(name: String): Boolean =
    query("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(name)).use { it.moveToFirst() }

internal fun SupportSQLiteDatabase.syncOrigins(local: String): SyncOrigins {
    if (!hasSyncTable("lan_book_origin")) return SyncOrigins(local)
    val family = query("SELECT source_book FROM lan_book_origin").use {
        check(it.moveToFirst())
        it.getString(0)
    }
    val catalog = query("SELECT entity_type,entity_id,source_version FROM lan_catalog_origin").use { rows ->
        buildMap {
            while (rows.moveToNext()) {
                put(CatalogKey(CatalogType.fromWire(rows.getString(0)), rows.getString(1)), rows.getString(2))
            }
        }
    }
    val versions = query(
        "SELECT entity_id,ordinal,source_version,source_parent,refund_version,recorded_at FROM lan_operation_origin",
    ).use { rows ->
        buildMap {
            while (rows.moveToNext()) {
                put(
                    rows.getString(0) to rows.getInt(1),
                    SyncVersionOrigin(
                        rows.getString(2), rows.getString(3), rows.getString(4),
                        rows.getString(5).takeIf(String::isNotEmpty)?.let(Instant::parse),
                    ),
                )
            }
        }
    }
    return SyncOrigins(family, catalog, versions)
}

internal fun SupportSQLiteDatabase.prepareSyncOrigins(family: String) {
    execSQL("CREATE TABLE IF NOT EXISTS lan_book_origin (source_book TEXT PRIMARY KEY NOT NULL)")
    execSQL(
        """CREATE TABLE IF NOT EXISTS lan_catalog_origin (
            source_version TEXT PRIMARY KEY NOT NULL,
            entity_type TEXT NOT NULL, entity_id TEXT NOT NULL, UNIQUE(entity_type, entity_id)
        )""",
    )
    execSQL(
        """CREATE TABLE IF NOT EXISTS lan_operation_origin (
            source_version TEXT PRIMARY KEY NOT NULL, source_parent TEXT,
            refund_version TEXT, recorded_at TEXT NOT NULL, entity_id TEXT NOT NULL,
            ordinal INTEGER NOT NULL, UNIQUE(entity_id, ordinal),
            FOREIGN KEY(entity_id) REFERENCES ledger_operations(id),
            FOREIGN KEY(source_parent) REFERENCES lan_operation_origin(source_version),
            FOREIGN KEY(refund_version) REFERENCES lan_operation_origin(source_version)
        )""",
    )
    execSQL("INSERT OR IGNORE INTO lan_book_origin (source_book) VALUES (?)", arrayOf(family))
}

internal fun SupportSQLiteDatabase.saveCatalogOrigins(entries: List<CopyCatalogVersion>) {
    for (entry in entries) {
        execSQL(
            """INSERT INTO lan_catalog_origin (source_version, entity_type, entity_id) VALUES (?,?,?)
                ON CONFLICT(entity_type,entity_id) DO NOTHING""",
            arrayOf(entry.version, entry.type.wire, entry.entity),
        )
    }
}

internal fun SupportSQLiteDatabase.saveOperationOrigins(entries: List<CopyOperationVersion>) {
    val ordinals = mutableMapOf<String, Int>()
    for (entry in entries) {
        val id = entry.value.id
        val ordinal = ordinals.getOrDefault(id, 0)
        ordinals[id] = ordinal + 1
        execSQL(
            """INSERT INTO lan_operation_origin
                (source_version, source_parent, refund_version, recorded_at, entity_id, ordinal)
                VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT(entity_id,ordinal) DO NOTHING""",
            arrayOf<Any?>(entry.version, entry.parent, entry.refundVersion, entry.recordedAt?.toString().orEmpty(), id, ordinal),
        )
    }
}

internal data class PendingSyncEntry(
    val reason: String,
    val incoming: CopyOperationVersion,
    val local: CopyOperationVersion?,
    val incomingCurrency: MoneyCurrency,
    val localCurrency: MoneyCurrency?,
    val names: Map<String, String>,
)

internal fun SupportSQLiteDatabase.inspectSyncInbox(
    ledger: BackupLedger, history: List<CopyOperationVersion>,
): List<PendingSyncEntry> {
    if (!hasSyncTable("lan_sync_pending")) return emptyList()
    val local = history.associateBy { it.value.id }
    val localCurrencies = ledger.accounts.associate { it.id to it.currency }
    val names = ledger.accounts.associate { it.id to it.name } + ledger.categories.associate { it.id to it.name }
    val packets = mutableMapOf<String, Pair<Map<String, CopyOperationVersion>, Map<String, MoneyCurrency>>>()
    return query(
        """SELECT version,entity,reason,packet FROM lan_sync_pending
        ORDER BY CASE reason WHEN 'conflict' THEN 0 WHEN 'resolved' THEN 2 ELSE 1 END,
            packet,entity,version"""
    ).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                val packet = rows.getString(3)
                val (versions, currencies) = packets.getOrPut(packet) {
                    query("SELECT payload FROM lan_sync_packets WHERE digest=?", arrayOf(packet)).use {
                        check(it.moveToFirst())
                        val bytes = it.getBlob(0)
                        try {
                            val copy = decodeSyncPacket(bytes).book
                            copy.versions.associateBy(CopyOperationVersion::version) to
                                copy.ledger.accounts.associate { account -> account.id to account.currency }
                        } finally {
                            bytes.fill(0)
                        }
                    }
                }
                val remote = versions.getValue(rows.getString(0))
                val current = local[rows.getString(1)]
                add(PendingSyncEntry(
                    rows.getString(2), remote, current, currencies.getValue(remote.value.accountId),
                    current?.let { localCurrencies.getValue(it.value.accountId) }, names,
                ))
            }
        }
    }
}

internal data class BookSyncSnapshot(val family: String, val payload: ByteArray)

internal fun BackupLedger.requirePortableOpeningDates() {
    val openings = operations.filter { it.kind == OperationKind.Opening }
        .associate { it.accountId to it.date }
    for (operation in assembleHistory(operations, revisions)) {
        val current = operation.current
        if (!current.cancelled && current.value.kind != OperationKind.Opening) {
            current.value.requireOpeningDates(openings)
        }
    }
}

internal fun Operation.requireOpeningDates(openings: Map<String, LocalDate>) {
    require(openings[accountId]?.isAfter(date) != true && openings[destinationId]?.isAfter(date) != true) {
        "Дата операции раньше начального остатка одного из выбранных счетов."
    }
}

internal fun syncCatalog(
    bookId: String, origins: SyncOrigins, local: BackupLedger, incoming: BookCopy,
): BackupLedger {
    require(local.catalogEvents.all { it.created }) { "В книге есть история изменений справочников." }
    val books = incoming.ledger
    val known = mutableMapOf<CatalogKey, Any>()
    for (bank in local.banks) known[CatalogKey(CatalogType.Bank, bank.id)] = bank
    for (account in local.accounts) known[CatalogKey(CatalogType.Account, account.id)] = account
    for (category in local.categories) known[CatalogKey(CatalogType.Category, category.id)] = category
    val data = mutableMapOf<CatalogKey, Any>()
    for (bank in books.banks) data[CatalogKey(CatalogType.Bank, bank.id)] = bank
    for (account in books.accounts) data[CatalogKey(CatalogType.Account, account.id)] = account
    for (category in books.categories) data[CatalogKey(CatalogType.Category, category.id)] = category
    for (entry in incoming.catalog) {
        val key = CatalogKey(entry.type, entry.entity)
        val current = known[key] ?: continue
        require(current == data[key] && catalogVersion(bookId, entry.type, entry.entity, origins) == entry.version) {
            "Версии справочника в открытых копиях различаются."
        }
    }
    val added = data.filterKeys { it !in known }.values
    return local.copy(
        banks = local.banks + added.filterIsInstance<Bank>(),
        accounts = local.accounts + added.filterIsInstance<Account>(),
        categories = local.categories + added.filterIsInstance<Category>(),
    )
}

internal data class SyncProjection(
    val accepted: List<CopyOperationVersion>,
    val allVersions: List<CopyOperationVersion>,
    val choices: List<SyncChoice>,
    val known: Int,
    val waiting: Map<String, String>,
)

internal fun mergeVersions(
    local: BackupLedger,
    history: List<CopyOperationVersion>,
    incoming: List<CopyOperationVersion>,
    localChoices: Map<String, SyncChoice>,
    incomingChoices: Map<String, SyncChoice>,
    archived: Set<String>,
): SyncProjection {
    var ledger = local
    val known = history.associateByTo(mutableMapOf(), CopyOperationVersion::version)
    val heads = history.associateByTo(mutableMapOf()) { it.value.id }
    val versions = history.toMutableList()
    val accepted = mutableListOf<CopyOperationVersion>()
    val decisions = mutableListOf<SyncChoice>()
    val waiting = linkedMapOf<String, String>()
    val records = incoming.associateBy(CopyOperationVersion::version)
    val closed = closedMonths(local.periods)
    val resolved = resolutionSlots(history, localChoices).toMutableSet()
    ledger.validate(resolved)
    val ordinal = history.groupingBy { it.value.id }.eachCount().toMutableMap()
    var duplicate = 0

    fun archive(parent: String?) {
        var current = parent
        while (current != null && current !in known && current in records) {
            if (current in waiting) waiting[current] = "resolved"
            current = records.getValue(current).parent
        }
    }

    for (entry in incoming) {
        val choice = incomingChoices[entry.version]
        val previous = known[entry.version]
        if (previous != null) {
            require(choice == localChoices[entry.version] && previous.contentHash(choice) == entry.contentHash(choice)) {
                "Повторная версия содержит другие данные."
            }
            duplicate++
            if (choice != null) archive(entry.parent)
            continue
        }
        if (entry.version in archived) {
            duplicate++
            continue
        }
        val head = heads[entry.value.id]
        val adapted = if (choice != null && head != null && choice.includes(head.version)) {
            entry.copy(parent = head.version)
        } else entry
        val remoteParent = records[entry.parent]
        val reason = when {
            adapted.parent != null && adapted.parent !in known ->
                if (head != null && (choice != null || adapted.parent in archived)) "conflict" else "dependency"
            adapted.parent != head?.version -> "conflict"
            adapted.refundVersion != null && adapted.refundVersion !in known -> "dependency"
            YearMonth.from(adapted.value.date) in closed -> "closed"
            head != null && YearMonth.from(head.value.date) in closed -> "closed"
            choice != null && remoteParent != null && YearMonth.from(remoteParent.value.date) in closed -> "closed"
            else -> null
        }
        if (reason != null) {
            waiting[entry.version] = reason
            continue
        }
        val candidate = if (head == null) {
            ledger.copy(operations = ledger.operations + adapted.value)
        } else {
            ledger.copy(revisions = ledger.revisions + Revision(adapted.value, requireNotNull(adapted.recordedAt), adapted.cancelled))
        }
        val slot = adapted.value.id to ordinal.getOrDefault(adapted.value.id, 0)
        try {
            candidate.validate(if (choice == null) resolved else resolved + slot)
        } catch (_: IllegalArgumentException) {
            waiting[entry.version] = "validation"
            continue
        } catch (_: ArithmeticException) {
            waiting[entry.version] = "validation"
            continue
        }
        if (choice != null) {
            resolved += slot
            decisions += choice
            archive(entry.parent)
        }
        ordinal[adapted.value.id] = slot.second + 1
        ledger = candidate
        accepted += adapted
        versions += adapted
        known[adapted.version] = adapted
        heads[adapted.value.id] = adapted
    }
    return SyncProjection(accepted, versions, decisions, duplicate, waiting)
}

internal fun CopyOperationVersion.contentHash(choice: SyncChoice? = null): String {
    val lineage = if (choice == null) listOf(parent.orEmpty()) else listOf(choice.first, choice.second)
    val parts = listOf(value.fingerprint(), refundVersion.orEmpty(), cancelled.toString()) + lineage
    // Порядок полей обычной версии совместим с уже сохранённой очередью.
    val content = if (choice == null) listOf(parts[0], parts[3], parts[1], parts[2]) else parts
    return syncHash(content.joinToString("/").toByteArray())
}

internal fun SupportSQLiteDatabase.archivedSyncVersions(): Set<String> {
    if (!hasSyncTable("lan_sync_pending")) return emptySet()
    return query("SELECT version FROM lan_sync_pending WHERE reason='resolved'").use { rows ->
        buildSet { while (rows.moveToNext()) add(rows.getString(0)) }
    }
}

internal fun syncHash(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

internal fun SupportSQLiteDatabase.prepareSyncInbox() {
    execSQL("CREATE TABLE IF NOT EXISTS lan_sync_packets (digest TEXT PRIMARY KEY NOT NULL,payload BLOB NOT NULL)")
    execSQL(
        """CREATE TABLE IF NOT EXISTS lan_sync_pending (
            version TEXT PRIMARY KEY NOT NULL, entity TEXT NOT NULL, content_hash TEXT NOT NULL,
            packet TEXT NOT NULL REFERENCES lan_sync_packets(digest), reason TEXT NOT NULL
        )""",
    )
}

internal fun SupportSQLiteDatabase.storeSyncInbox(
    packet: ByteArray, incoming: List<CopyOperationVersion>, outcome: SyncProjection,
    choices: Map<String, SyncChoice>,
): SyncOutcome {
    prepareSyncInbox()
    val waiting = outcome.waiting
    val digest = syncHash(packet)
    if (waiting.isNotEmpty()) execSQL("INSERT OR IGNORE INTO lan_sync_packets VALUES (?,?)", arrayOf(digest, packet))
    for (entry in incoming) {
        val content = entry.contentHash(choices[entry.version])
        val archived = query(
            "SELECT content_hash,reason FROM lan_sync_pending WHERE version=?", arrayOf(entry.version),
        ).use { row ->
            if (!row.moveToFirst()) false else {
                require(row.getString(0) == content) { "Повторная версия содержит другие данные." }
                row.getString(1) == "resolved"
            }
        }
        if (archived) continue
        val reason = waiting[entry.version]
        if (reason == null) {
            execSQL("DELETE FROM lan_sync_pending WHERE version=?", arrayOf(entry.version))
        } else {
            execSQL("INSERT OR IGNORE INTO lan_sync_pending VALUES (?,?,?,?,?)",
                arrayOf(entry.version, entry.value.id, content, digest, reason))
            execSQL("UPDATE lan_sync_pending SET reason=? WHERE version=?", arrayOf(reason, entry.version))
        }
    }
    execSQL("DELETE FROM lan_sync_packets WHERE NOT EXISTS (SELECT 1 FROM lan_sync_pending WHERE packet=digest)")
    val counts = query("SELECT reason,COUNT(*) FROM lan_sync_pending WHERE reason<>'resolved' GROUP BY reason ORDER BY reason").use { rows ->
        buildMap { while (rows.moveToNext()) put(rows.getString(0), rows.getInt(1)) }
    }
    return SyncOutcome(outcome.accepted.size, outcome.known, counts)
}

