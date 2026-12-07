package ru.crown.finance.ledger

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

@Entity(tableName = "book_identity")
internal data class BookRow(@PrimaryKey val id: String, val name: String)

@Dao
internal interface BookIdentityDao {
    @Query("SELECT * FROM book_identity")
    suspend fun entries(): List<BookRow>

    @Insert
    suspend fun insert(book: BookRow)
}

@Database(
    entities = [
        BookRow::class, AccountRow::class, OperationRow::class, RevisionRow::class, CategoryRow::class,
        PeriodEvent::class, Reconciliation::class, StatementReceipt::class, Bank::class,
        TagEvent::class, TagAssignment::class, FilterEvent::class, CategoryRuleEvent::class, BonusProgramEvent::class, BonusEntryEvent::class, DepositEvent::class, PlanningEvent::class, CatalogEvent::class, CalendarMatchEvent::class, InvestmentVersion::class,
    ],
    version = 17,
    exportSchema = true,
)
internal abstract class BookDatabase : RoomDatabase() {
    abstract fun identity(): BookIdentityDao
    abstract fun ledger(): LedgerDao
    abstract fun revisions(): RevisionDao
    abstract fun categories(): CategoryDao
    abstract fun control(): ControlDao
    abstract fun statements(): StatementDao
    abstract fun banks(): BankDao
    abstract fun organization(): OrganizationDao
    abstract fun classification(): ClassificationDao
    abstract fun bonuses(): BonusDao
    abstract fun deposits(): DepositDao
    abstract fun planning(): PlanningDao
    abstract fun catalog(): CatalogHistoryDao
    abstract fun calendarMatches(): CalendarMatchesDao
    abstract fun investments(): InvestmentDao
}

internal val bookMigrations = arrayOf(historyMigration, categoriesMigration, detailsMigration, controlMigration, statementMigration, catalogsMigration, organizationMigration, classificationMigration, bonusMigration, depositMigration, planningMigration, calendarMigration, catalogHistoryMigration, calendarMatchesMigration, accountCurrenciesMigration, investmentsMigration)

internal class BookRepository(
    context: Context,
    private val path: File = File(context.noBackupFilesDir, "mobile-book-v1"),
) {
    companion object { private val envelopeMutex = Mutex() }
    private val app = context.applicationContext
    private val keys = BookKeys()
    val exists get() = path.exists()

    suspend fun create(name: String, password: CharArray): Pair<BookSession, String> =
        create(name, password, null)

    suspend fun restore(
        newPassword: CharArray,
        backupPassword: CharArray,
        read: () -> InputStream,
    ): Pair<BookSession, String> {
        check(!exists)
        val backup = inspectBackup(backupPassword, read)
        try {
            return create(backup.title, newPassword, backup)
        } finally {
            backup.sync?.clear()
        }
    }

    suspend fun receiveCopy(copy: BookCopy, password: CharArray): Pair<BookSession, String> =
        create(copy.ledger.title, password, copy.ledger, copy)

    suspend fun inspectBackup(password: CharArray, read: () -> InputStream): BackupLedger =
        withContext(Dispatchers.IO) { read().use { PortableBackup.open(it, password) } }

    private suspend fun create(
        name: String,
        password: CharArray,
        backup: BackupLedger?,
        copy: BookCopy? = null,
    ): Pair<BookSession, String> = withContext(Dispatchers.IO) {
        check(!exists)
        require(name.trim().length in 1..100)
        val staging = Files.createTempDirectory(path.parentFile!!.toPath(), "book-stage-").toFile()
        try {
            val prepared = keys.create(password)
            try {
                publish(staging, name.trim(), prepared, backup, copy)
                openDatabase(prepared.id, prepared.key) to prepared.recoveryCode
            } finally {
                prepared.key.fill(0)
            }
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    private suspend fun publish(
        staging: File,
        title: String,
        prepared: BookKeys.Creation,
        backup: BackupLedger?,
        copy: BookCopy?,
    ) {
        val material = prepared.key.copyOf()
        val database = connect(File(staging, "ledger.db"), material)
        try {
            database.withTransaction {
                database.identity().insert(BookRow(prepared.id, title))
                if (backup != null) {
                    restoreLedger(database, backup)
                    backup.sync?.restore(database.openHelper.writableDatabase)
                }
                if (copy != null) {
                    val storage = database.openHelper.writableDatabase
                    copy.saveSourceVersions(storage)
                    storage.query("PRAGMA foreign_key_check").use { check(!it.moveToFirst()) }
                    storage.query("PRAGMA integrity_check").use {
                        check(it.moveToFirst() && it.getString(0) == "ok" && !it.moveToNext())
                    }
                }
            }
        } finally {
            try {
                database.close()
            } finally {
                material.fill(0)
            }
        }
        File(staging, "key-envelope.json").outputStream().use {
            it.write(prepared.metadata)
            it.fd.sync()
        }
        check(!exists)
        Files.move(staging.toPath(), path.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    private suspend fun restoreLedger(database: BookDatabase, backup: BackupLedger) {
        for (bank in backup.banks) database.banks().insert(bank)
        for (event in backup.catalogEvents) database.catalog().insert(event)
        for (event in backup.calendarMatchEvents) database.calendarMatches().insert(event)
        for (version in backup.investmentVersions) database.investments().insert(version)
        for (event in backup.planningEvents) database.planning().insert(event)
        for (event in backup.depositEvents) database.deposits().insert(event)
        for (event in backup.bonuses.programEvents) database.bonuses().insert(event)
        for (event in backup.bonuses.entryEvents) database.bonuses().insert(event)
        for (event in backup.ruleEvents) database.classification().insert(event)
        for (event in backup.organization.tagEvents) database.organization().insert(event)
        for (event in backup.organization.assignments) database.organization().insert(event)
        for (event in backup.organization.filterEvents) database.organization().insert(event)
        database.ledger().insertAccounts(backup.accounts.mapIndexed { index, account ->
            AccountRow(account.id, account.name, index, account.bankId, account.kind.wireName, account.currency.name)
        })
        for (category in backup.categories) database.categories().insert(category.toRow())
        database.ledger().insertOperations(backup.operations.map(Operation::toRow))
        for (event in backup.periods) database.control().insert(event.copy(sequence = 0))
        for (result in backup.reconciliations) database.control().insert(result)
        for (receipt in backup.statementReceipts) database.statements().insert(receipt)
        for (revision in backup.revisions) {
            database.revisions().insert(
                RevisionRow(
                    recordedAt = requireNotNull(revision.recordedAt).toEpochMilli(),
                    cancelled = revision.cancelled,
                    value = revision.value.toRow(),
                ),
            )
        }
    }

    suspend fun changePassword(bookId: String, credential: CharArray, kind: CredentialKind, password: CharArray) = withContext(Dispatchers.IO) {
        envelopeMutex.withLock {
            val file = File(path, "key-envelope.json")
            check(file.isFile && file.length() in 1..4096)
            val before = file.readBytes()
            val replacement = keys.changePassword(before, bookId, credential, kind, password)
            try { replaceKeyEnvelope(file, before, replacement) } finally { replacement.fill(0) }
        }
    }

    suspend fun open(credential: CharArray, kind: CredentialKind): BookSession = withContext(Dispatchers.IO) {
        val envelope = File(path, "key-envelope.json")
        check(envelope.isFile && envelope.length() in 1L..4096L)
        val metadata = envelopeMutex.withLock { envelope.readBytes() }
        val unlocked = keys.unlock(metadata, credential, kind)
        try {
            openDatabase(unlocked.id, unlocked.key)
        } finally {
            unlocked.key.fill(0)
        }
    }

    private suspend fun openDatabase(id: String, input: ByteArray): BookSession {
        val file = File(path, "ledger.db")
        check(file.isFile)
        val material = input.copyOf()
        val db = connect(file, material)
        try {
            val identity = db.identity().entries().single()
            check(identity.id == id)
            return BookSession(identity, db, material)
        } catch (error: Exception) {
            db.close()
            material.fill(0)
            throw error
        }
    }

    private fun connect(file: File, material: ByteArray): BookDatabase {
        var database: BookDatabase? = null
        try {
            System.loadLibrary("sqlcipher")
            database = Room.databaseBuilder(app, BookDatabase::class.java, file.absolutePath)
                .openHelperFactory(SupportOpenHelperFactory(material))
                .addMigrations(*bookMigrations)
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                .build()
            database.openHelper.writableDatabase.query("PRAGMA cipher_version").use { cursor ->
                check(cursor.moveToFirst() && !cursor.getString(0).isNullOrEmpty())
            }
            return database
        } catch (error: Throwable) {
            database?.close()
            material.fill(0)
            throw error
        }
    }
}

internal class BookSession(
    val identity: BookRow,
    private val db: BookDatabase,
    private val key: ByteArray,
) : AutoCloseable {
    private val dao get() = db.ledger()

    private suspend fun history() = assembleHistory(
        dao.operations().map(OperationRow::toOperation),
        db.revisions().all().map(RevisionRow::toRevision),
    )

    private suspend fun catalogs() = CatalogState.from(dao.accounts().map(AccountRow::toAccount), db.categories().all().map(CategoryRow::toCategory), db.banks().all(), db.catalog().events())

    suspend fun saveCatalog(expected: CatalogVersion, value: CatalogValue) = db.withTransaction {
        val state = catalogs()
        require(value.key == expected.value.key)
        state.check(value, expected)
        if (value.type == CatalogType.Account && value.kind != AccountKind.Brokerage.wireName &&
            expected.value.kind == AccountKind.Brokerage.wireName
        ) {
            require(!db.investments().usesAccount(value.id)) {
                "На счёте есть история инвестиций. Сохраните вид брокерского счёта"
            }
        }
        db.catalog().insert(value.event(expected, Instant.now().toEpochMilli()))
    }

    suspend fun snapshot(month: YearMonth, currency: MoneyCurrency = MoneyCurrency.RUB): LedgerSnapshot = db.withTransaction {
        val catalogs = catalogs()
        val accounts = catalogs.accounts.filter { it.currency == currency }
        val ids = accounts.map(Account::id).toSet()
        val history = history().filter { it.current.value.accountId in ids }
        val active = history.mapNotNull { item -> item.current.value.takeUnless { item.current.cancelled } }
        LedgerSnapshot.from(month, accounts, active, currency).copy(
            history = history, categories = catalogs.categories, catalogHistory = catalogs.history.toList(),
            calendarMatchEvents = db.calendarMatches().events().filter { it.key.accountId in ids },
            investmentVersions = db.investments().versionsForCurrency(currency.name),
            availableCurrencies = MoneyCurrency.entries.filter { it == MoneyCurrency.RUB || it in catalogs.accountCurrencies.values },
            periods = db.control().periods(), reconciliations = db.control().reconciliations().filter { it.accountId in ids },
            statementReceipts = db.statements().all(), banks = catalogs.banks, organization = organization(), ruleEvents = db.classification().events(), bonuses = bonuses(), depositEvents = db.deposits().events(), planningEvents = db.planning().events(),
        )
    }

    suspend fun transferPreflight(): String = db.withTransaction {
        describeTransfer(db.openHelper.readableDatabase)
    }

    private suspend fun backupLedger(): BackupLedger =
        BackupLedger(
                identity.name, dao.accounts().map(AccountRow::toAccount),
                dao.operations().map(OperationRow::toOperation),
                db.revisions().all().map(RevisionRow::toRevision),
                db.categories().all().map(CategoryRow::toCategory),
                db.control().periods(), db.control().reconciliations(), db.statements().all(), db.banks().all(), organization(), db.classification().events(), bonuses(), db.deposits().events(), db.planning().events(), db.catalog().events(), db.calendarMatches().events(), db.investments().versions(),
        )

    suspend fun backup(password: CharArray): ByteArray = withContext(Dispatchers.IO) {
        val ledger = db.withTransaction {
            backupLedger().copy(sync = db.openHelper.readableDatabase.syncBackup(identity.id))
        }
        try {
            PortableBackup.seal(ledger, password)
        } finally {
            ledger.sync?.clear()
        }
    }

    suspend fun copyForWindows(): ByteArray = withContext(Dispatchers.IO) {
        db.withTransaction {
            val store = db.openHelper.writableDatabase
            val sections = unsupportedTransferSections(store)
            require(sections.isEmpty()) { "Перенос пока не поддерживает: " + sections.sorted().joinToString() + "." }
            val ledger = backupLedger()
            ledger.requirePortableOpeningDates()
            portableSnapshot(store, ledger).payload
        }
    }

    suspend fun syncSnapshot(): BookSyncSnapshot = withContext(Dispatchers.IO) {
        db.withTransaction {
            val store = db.openHelper.writableDatabase
            val ledger = backupLedger()
            if (!store.hasSyncTable("lan_book_origin")) ledger.requirePortableOpeningDates()
            portableSnapshot(store, ledger)
        }
    }

    private fun portableSnapshot(store: SupportSQLiteDatabase, ledger: BackupLedger): BookSyncSnapshot {
        val origins = store.syncOrigins(identity.id)
        val versions = buildSourceHistory(identity.id, ledger, origins)
        val choices = store.syncChoices()
        val data = encodeBookForWindows(identity.id, ledger, origins, versions, choices)
        try {
            val catalog = buildList {
                ledger.banks.forEach { add(CatalogKey(CatalogType.Bank, it.id)) }
                ledger.accounts.forEach { add(CatalogKey(CatalogType.Account, it.id)) }
                ledger.categories.forEach { add(CatalogKey(CatalogType.Category, it.id)) }
            }.map { key ->
                CopyCatalogVersion(key.type, key.id, catalogVersion(identity.id, key.type, key.id, origins))
            }
            store.prepareSyncOrigins(origins.family)
            store.saveCatalogOrigins(catalog)
            store.saveOperationOrigins(versions)
            val packet = encodeSyncPacket(data, choices)
            if (packet !== data) data.fill(0)
            return BookSyncSnapshot(origins.family, packet)
        } catch (problem: Throwable) {
            data.fill(0)
            throw problem
        }
    }

    suspend fun receiveVersions(packet: ByteArray): SyncOutcome = withContext(Dispatchers.IO) {
        val decoded = decodeSyncPacket(packet)
        val incoming = decoded.book
        db.withTransaction {
            val store = db.openHelper.writableDatabase
            val origins = store.syncOrigins(identity.id)
            require(incoming.sourceBook == origins.family) { "На устройствах открыты разные книги." }
            val local = backupLedger()
            val combined = syncCatalog(identity.id, origins, local, incoming)
            val history = buildSourceHistory(identity.id, local, origins)
            val outcome = mergeVersions(
                combined, history, incoming.versions, store.syncChoices(),
                decoded.choices, store.archivedSyncVersions(),
            )
            for (bank in combined.banks.drop(local.banks.size)) db.banks().insert(bank)
            dao.insertAccounts(combined.accounts.drop(local.accounts.size).mapIndexed { index, account ->
                AccountRow(account.id, account.name, local.accounts.size + index, account.bankId, account.kind.wireName, account.currency.name)
            })
            for (category in combined.categories.drop(local.categories.size)) db.categories().insert(category.toRow())
            store.prepareSyncOrigins(origins.family)
            store.saveCatalogOrigins(incoming.catalog)
            saveSyncProjection(store, outcome)
            store.storeSyncInbox(packet, incoming.versions, outcome, decoded.choices)
        }
    }

    private suspend fun saveSyncProjection(store: SupportSQLiteDatabase, outcome: SyncProjection) {
        for (entry in outcome.accepted) {
            val row = entry.value.toRow()
            if (entry.parent == null) {
                dao.insertOperations(listOf(row))
            } else {
                db.revisions().insert(
                    RevisionRow(recordedAt = requireNotNull(entry.recordedAt).toEpochMilli(), cancelled = entry.cancelled, value = row),
                )
            }
        }
        store.saveOperationOrigins(outcome.allVersions)
        outcome.choices.forEach(store::saveSyncChoice)
    }

    suspend fun chooseSyncVersion(incomingId: String, expected: String, takeIncoming: Boolean): String =
        withContext(Dispatchers.IO) {
            db.withTransaction {
                val store = db.openHelper.writableDatabase
                val origins = store.syncOrigins(identity.id)
                val choices = store.syncChoices()
                val packet = store.query(
                    """SELECT b.payload FROM lan_sync_pending p JOIN lan_sync_packets b ON b.digest=p.packet
                        WHERE p.version=? AND p.reason='conflict'""",
                    arrayOf(incomingId),
                ).use { rows ->
                    require(rows.moveToFirst()) { "Конфликт уже изменился. Откройте список заново." }
                    val bytes = rows.getBlob(0)
                    try { decodeSyncPacket(bytes) } finally { bytes.fill(0) }
                }
                require(packet.book.sourceBook == origins.family) { "Пакет относится к другой книге." }
                val entries = packet.book.versions.associateBy(CopyOperationVersion::version)
                val remote = entries.getValue(incomingId)
                val ledger = backupLedger()
                val history = buildSourceHistory(identity.id, ledger, origins)
                val current = history.lastOrNull { it.value.id == remote.value.id }
                require(current != null && current.version == expected) { "Местная версия уже изменилась. Сравните записи заново." }
                require(current.value.kind != OperationKind.Opening && remote.value.kind != OperationKind.Opening) {
                    "Начальные остатки требуют ручной сверки."
                }
                requireOpenDates(ledger.periods, current.value.date, remote.value.date)
                val selected = if (takeIncoming) remote else current
                val merged = selected.copy(version = UUID.randomUUID().toString(), parent = current.version, recordedAt = Instant.now())
                val (first, second) = listOf(current.version, remote.version).sorted()
                val decision = SyncChoice(merged.version, merged.value.id, first, second)
                val projection = mergeVersions(ledger, history, listOf(merged), choices, mapOf(merged.version to decision), emptySet())
                require(projection.accepted.size == 1) { "Решение нарушает связи или ограничения журнала." }
                saveSyncProjection(store, projection)
                var parent: String? = incomingId
                while (parent != null) {
                    val knownParent = store.query(
                        "SELECT 1 FROM lan_sync_pending WHERE version=? AND entity=?", arrayOf(parent, merged.value.id),
                    ).use { it.moveToFirst() }
                    if (!knownParent) break
                    store.execSQL("UPDATE lan_sync_pending SET reason='resolved' WHERE version=?", arrayOf(parent))
                    parent = entries.getValue(parent).parent
                }
                "Решение сохранено. Оно будет передано при следующем обмене."
            }
        }

    suspend fun pendingVersions(): List<PendingSyncEntry> = withContext(Dispatchers.IO) {
        db.withTransaction {
            val store = db.openHelper.readableDatabase
            val ledger = backupLedger()
            val history = buildSourceHistory(identity.id, ledger, store.syncOrigins(identity.id))
            store.inspectSyncInbox(ledger, history)
        }
    }

    suspend fun retryVersions(): SyncOutcome = withContext(Dispatchers.IO) {
        val packets = db.withTransaction {
            val store = db.openHelper.readableDatabase
            if (!store.hasSyncTable("lan_sync_packets")) return@withTransaction emptyList()
            store.query(
                """SELECT payload FROM lan_sync_packets b WHERE EXISTS (
                    SELECT 1 FROM lan_sync_pending p WHERE p.packet=b.digest AND p.reason<>'resolved'
                ) ORDER BY b.rowid""",
            ).use { rows ->
                buildList { while (rows.moveToNext()) add(rows.getBlob(0)) }
            }
        }
        try {
            var result = SyncOutcome(0, 0, emptyMap())
            for (packet in packets) {
                val next = receiveVersions(packet)
                result = SyncOutcome(result.applied + next.applied, result.known + next.known, next.waiting)
            }
            result
        } finally {
            packets.forEach { it.fill(0) }
        }
    }

    suspend fun update(month: YearMonth, currency: MoneyCurrency = MoneyCurrency.RUB, change: suspend () -> Unit): LedgerSnapshot = db.withTransaction {
        change()
        snapshot(month, currency)
    }

    suspend fun addAccount(
        name: String, opening: Long, date: LocalDate,
        bankId: String? = null, kind: AccountKind = AccountKind.Other, currency: MoneyCurrency = MoneyCurrency.RUB,
    ) = db.withTransaction {
        val title = name.trim()
        require(opening != Long.MIN_VALUE) { "Начальный остаток превышает допустимый диапазон" }
        require(title.length in 1..100) { "Введите название счёта" }
        if (opening != 0L) requireOpenDates(db.control().periods(), date)
        val state = catalogs()
        val value = CatalogValue(CatalogType.Account, UUID.randomUUID().toString(), title, bankId = bankId, kind = kind.wireName)
        state.check(value, null)
        val row = AccountRow(value.id, title, state.accounts.size, bankId, kind.wireName, currency.name)
        dao.insertAccounts(listOf(row))
        db.catalog().insert(value.event(null, Instant.now().toEpochMilli()))
        if (opening != 0L) {
            dao.insertOperations(
                listOf(OperationRow(
                    UUID.randomUUID().toString(), OperationKind.Opening.wireName, date.toString(),
                    row.id, opening, "Начальный остаток", null, 0,
                )),
            )
        }
    }

    private suspend fun validateLinkedOperation(operation: Operation) {
        if (!db.openHelper.writableDatabase.hasSyncTable("lan_book_origin")) return
        val openings = dao.openingOperations(operation.accountId, operation.destinationId)
            .associate { it.accountId to LocalDate.parse(it.date) }
        operation.requireOpeningDates(openings)
        operation.requireWindowsCategories()
    }

    suspend fun addOperation(operation: Operation) = db.withTransaction {
        require(operation.kind != OperationKind.Opening)
        requireOpenDates(db.control().periods(), operation.date)
        validateLinkedOperation(operation)
        validateCategory(operation)
        checkRefundSource(operation)
        val retained = if (operation.kind == OperationKind.Refund) history().single { it.id == operation.refundOf }.current.value else null
        catalogs().financialReferences(operation, purchase = retained)
        dao.insertOperations(listOf(operation.toRow()))
        validateRefunds(history())
    }

    suspend fun reviseOperation(expected: Operation, replacement: Operation?) = db.withTransaction {
        val id = expected.id
        val original = requireNotNull(dao.original(id)) { "Операция не найдена" }
        val revision = db.revisions().latest(id)
        require(revision?.cancelled != true) { "Операция уже отменена" }
        val current = revision?.value?.toOperation() ?: original.toOperation()
        require(current == expected) { "Операция изменилась. Откройте её заново" }
        val next = replacement ?: current
        requireOpenDates(db.control().periods(), current.date, next.date)
        if (replacement != null) {
            validateLinkedOperation(next)
            checkRefundSource(next)
            val purchase = if (next.kind == OperationKind.Refund) history().single { it.id == next.refundOf }.current.value else null
            catalogs().financialReferences(next, current, purchase)
        }
        require(next.id == id && current.kind != OperationKind.Opening && next.kind != OperationKind.Opening)
        val ids = dao.accounts().map(AccountRow::id).toSet()
        require(next.accountId in ids && (next.destinationId == null || next.destinationId in ids)) {
            "Выберите счета из открытой книги"
        }
        validateCategory(next)
        require(replacement == null || replacement != current) { "Поля операции не изменились" }
        db.revisions().insert(
            RevisionRow(recordedAt = Instant.now().toEpochMilli(), cancelled = replacement == null, value = next.toRow()),
        )
        validateRefunds(history())
    }

    suspend fun importStatement(
        document: StatementDocument,
        accountId: String,
        choices: List<ImportChoice>,
    ) = db.withTransaction {
        require(document.rows.size <= MAX_STATEMENT_ROWS && choices.isNotEmpty())
        require(choices.map(ImportChoice::position).distinct().size == choices.size)
        val snapshot = snapshot(YearMonth.now())
        require(snapshot.balances.any { it.account.id == accountId }) { "Для выписки выберите счёт в рублях" }
        val candidates = previewStatement(document, snapshot, accountId).associateBy { it.row.position }
        for (choice in choices) {
            val candidate = requireNotNull(candidates[choice.position]) { "Строка выписки не найдена" }
            val row = candidate.row
            if (candidate.status == ImportStatus.Duplicate) continue
            require(candidate.status != ImportStatus.Conflict) { "Внешний ID уже записан с другими данными" }
            val operation = choice.operation
            if (choice.linkExisting) {
                require(candidate.matching.any { it == operation }) { "Выберите совпадающую текущую операцию" }
            } else {
                require(candidate.status != ImportStatus.PossibleDuplicate || choice.reviewed) {
                    "Для возможного повтора выберите существующую операцию или проверьте новую"
                }
                require(!row.needsReview || choice.reviewed || operation.kind == OperationKind.Transfer) {
                    "Проверьте вид перевода или возврата из выписки"
                }
                require(operation.kind != OperationKind.Opening && (operation.accountId == accountId || operation.destinationId == accountId))
                val movement = operation.movementFor(accountId)
                require((movement > 0) == (row.signedMinor > 0)) { "Движение по счёту не совпадает со знаком в выписке" }
                require(choice.reviewed || operation.matchesStatement(accountId, row)) {
                    "Исправленную строку нужно проверить перед записью"
                }
                addOperation(operation)
            }
            db.statements().insert(StatementReceipt(
                document.key(accountId, row), row.payloadHash, operation.id, operation.fingerprint(),
            ))
        }
    }

    suspend fun setPeriodClosed(month: YearMonth, closed: Boolean, reason: String) = db.withTransaction {
        require(month.year in 1900..9999)
        val events = db.control().periods()
        require((month in closedMonths(events)) != closed) { "Состояние периода уже изменилось" }
        require(reason.trim().length <= 200)
        require(closed || reason.isNotBlank()) { "Укажите причину открытия периода" }
        db.control().insert(PeriodEvent(
            month = month.toString(), closed = closed, reason = reason.trim(), recordedAt = Instant.now().toEpochMilli(),
        ))
    }

    suspend fun reconcile(preview: ReconciliationPreview, actualMinor: Long) = db.withTransaction {
        val current = previewReconciliation(history(), catalogs().accounts, preview.accountId, preview.date)
        require(current == preview) { "Данные изменились. Выполните сверку заново" }
        require(actualMinor != Long.MIN_VALUE) { "Сумма превышает допустимый диапазон" }
        db.control().insert(Reconciliation(
            UUID.randomUUID().toString(), preview.accountId, preview.date.toString(), actualMinor,
            preview.calculatedMinor.toString(), preview.fingerprint, Instant.now().toEpochMilli(),
        ))
    }

    suspend fun saveCalendarMatch(plan: PlanningEvent, key: CalendarPaymentKey, expected: CalendarMatchEvent?, operation: Operation?) = db.withTransaction {
        val plans = db.planning().events()
        require(plans.any { it == plan }) { "Версия календаря не найдена" }
        val payment = calendarPayment(plan, key)
        val events = db.calendarMatches().events()
        val previous = currentCalendarMatches(events).firstOrNull { it.key == key }
        require(previous == expected) { "Сопоставление изменилось. Откройте календарь заново" }
        val history = history()
        val sourceSequence: Long
        val sourceId: String
        val sourceVersion: String
        if (operation == null) {
            require(previous != null && !previous.cancelled) { "Сопоставление уже снято" }
            sourceSequence = previous.calendarSequence
            sourceId = previous.operationId
            sourceVersion = previous.operationVersion
        } else {
            require(currentPlans(plans).firstOrNull { it.id == plan.id } == plan && !plan.archived) { "Календарь изменился. Откройте его заново" }
            val current = history.firstOrNull { it.id == operation.id }?.current
            require(current != null && !current.cancelled && current.value == operation) { "Операция изменилась. Выберите её заново" }
            require(operation.matchesPayment(key.accountId, payment)) { "Дата и движение операции не совпадают с ожиданием" }
            sourceSequence = plan.sequence
            sourceId = operation.id
            sourceVersion = operation.fingerprint()
        }
        val event = CalendarMatchEvent(key = key, calendarSequence = sourceSequence, operationId = sourceId, operationVersion = sourceVersion,
            cancelled = operation == null, previousSequence = previous?.sequence, recordedAt = Instant.now().toEpochMilli())
        validateCalendarMatches(events + event.copy(sequence = (events.lastOrNull()?.sequence ?: 0) + 1), plans, dao.accounts().filter { it.currency == "RUB" }.map { it.id }.toSet(), history)
        db.calendarMatches().insert(event)
    }

    suspend fun saveInvestment(id: String, position: InvestmentPosition, expected: InvestmentVersion?, archived: Boolean) = db.withTransaction {
        require(id.length in 1..64)
        val versions = db.investments().versions()
        val current = currentInvestmentVersions(versions)
        val previous = current.firstOrNull { it.positionId == id }
        require(previous == expected) { "Инвестиционная позиция изменилась. Откройте её заново" }
        require(previous != null || !archived)
        require(versions.size < 10_000) { "Достигнут предел истории инвестиционных позиций" }
        val catalogs = catalogs()
        checkInvestmentEdit(position, previous?.position(), catalogs.accounts)
        if (previous == null) require(!catalogs.archived(CatalogType.Account, position.accountId)) { "Выберите действующий счёт" }
        if (!archived) require(current.none {
            it.positionId != id && !it.archived && it.position().let { row ->
                row.accountId == position.accountId && row.code == position.code
            }
        }) { "Бумага с этим кодом уже есть на выбранном счёте" }
        val payload = encodeInvestment(position)
        require(previous == null || previous.archived != archived || previous.payload != payload) { "Позиция не изменилась" }
        db.investments().insert(InvestmentVersion(positionId = id, accountId = position.accountId, payload = payload, archived = archived, recordedAt = Instant.now().toEpochMilli()))
    }

    suspend fun savePlan(id: String, name: String, value: PlanningConditions, expected: PlanningEvent?, archived: Boolean) = db.withTransaction {
        require(id.length in 1..64)
        val title = name.trim()
        require(title.length in 1..80) { "Введите название плана" }
        val current = currentPlans(db.planning().events())
        val previous = current.firstOrNull { it.id == id }
        require(previous == expected) { "План изменился. Откройте его заново" }
        require(previous == null || previous.kind == value.kind.wire) { "Нельзя изменить вид сохранённого плана" }
        require(!archived || previous != null)
        require(archived || current.none { it.id != id && it.kind == value.kind.wire && !it.archived && it.name.equals(title, true) }) { "Такой действующий план уже есть" }
        require(archived || previous?.archived == false || current.count { it.kind == value.kind.wire && !it.archived } < 1000) { "Уже сохранено 1000 действующих планов этого вида" }
        validatePlanReferences(value, dao.accounts().filter { it.currency == "RUB" }.map(AccountRow::id).toSet(), db.categories().all().map(CategoryRow::id).toSet())
        val payload = encodePlan(value)
        require(previous == null || previous.name != title || previous.payload != payload || previous.archived != archived) { "План не изменился" }
        db.planning().insert(PlanningEvent(id = id, kind = value.kind.wire, name = title, payload = payload, archived = archived, recordedAt = Instant.now().toEpochMilli()))
    }

    suspend fun saveDeposit(id: String, name: String, scenario: DepositScenario, expected: DepositEvent?, archived: Boolean) = db.withTransaction {
        require(id.length in 1..64)
        val title = name.trim()
        require(title.length in 1..80) { "Введите название сценария" }
        val current = currentDeposits(db.deposits().events())
        val previous = current.firstOrNull { it.id == id }
        require(previous == expected) { "Сценарий изменился. Откройте его заново" }
        require(!archived || expected != null)
        require(archived || current.none { it.id != id && !it.archived && it.name.equals(title, true) }) { "Такой действующий сценарий уже есть" }
        require(archived || previous?.archived == false || current.count { !it.archived } < 1000) { "В книге уже 1000 действующих сценариев" }
        forecastDeposit(scenario)
        val payload = encodeDeposit(scenario)
        require(previous == null || previous.name != title || previous.payload != payload || previous.archived != archived) { "Сценарий не изменился" }
        db.deposits().insert(DepositEvent(id = id, name = title, payload = payload, archived = archived, recordedAt = Instant.now().toEpochMilli()))
    }

    private suspend fun bonuses() = BonusState(db.bonuses().programs(), db.bonuses().entries())

    suspend fun saveBonusProgram(name: String, expected: BonusProgramEvent?, archived: Boolean) = db.withTransaction {
        val title = name.trim()
        require(title.length in 1..80) { "Введите название программы" }
        val current = bonuses().programs
        require(expected == null || current.firstOrNull { it.id == expected.id } == expected) { "Программа изменилась. Откройте её заново" }
        require(expected != null || (!archived && current.size < 1000))
        require(current.none { it.id != expected?.id && it.name.equals(title, true) }) { "Такая программа уже есть" }
        require(expected == null || title != expected.name || archived != expected.archived) { "Программа не изменилась" }
        db.bonuses().insert(BonusProgramEvent(id = expected?.id ?: UUID.randomUUID().toString(), name = title, archived = archived, recordedAt = Instant.now().toEpochMilli()))
    }

    suspend fun saveBonusEntry(value: BonusEntryEvent, expected: BonusEntryEvent?) = db.withTransaction {
        val state = bonuses()
        val previous = state.entries.firstOrNull { it.id == value.id }
        require(previous == expected) { "Запись изменилась. Откройте её заново" }
        require(previous?.cancelled != true) { "Запись уже отменена" }
        val event = value.copy(sequence = 0, recordedAt = Instant.now().toEpochMilli())
        event.validate()
        val program = requireNotNull(state.programs.firstOrNull { it.id == value.programId }) { "Программа не найдена" }
        require(!program.archived || (event.cancelled && previous?.programId == event.programId)) { "Программа в архиве" }
        if (event.cancelled) require(previous != null && event.sameFact(previous)) { "При отмене нельзя менять запись" }
        else require(previous == null || !event.sameFact(previous)) { "Запись не изменилась" }
        val validated = state.copy(entryEvents = state.entryEvents + event.copy(sequence = (state.entryEvents.lastOrNull()?.sequence ?: 0) + 1))
        validated.validate(db.categories().all().map(CategoryRow::toCategory), dao.operations().map(OperationRow::id).toSet())
        db.bonuses().insert(event)
    }

    suspend fun saveRule(rule: CategoryRule, expected: CategoryRuleEvent?) = db.withTransaction {
        val events = db.classification().events()
        val current = currentRules(events)
        val previous = current.firstOrNull { it.id == rule.id }
        require(previous == expected) { "Правило изменилось. Откройте его заново" }
        require(expected != null || current.size < 1000) { "В книге уже 1000 правил" }
        require(current.none { it.id != rule.id && it.name.equals(rule.name, true) }) { "Такое правило уже есть" }
        require(expected == null || expected.rule() != rule) { "Правило не изменилось" }
        require(db.categories().find(rule.categoryId)?.kind == rule.kind.wireName) { "Выберите категорию того же вида" }
        require(rule.accountId == null || dao.accounts().any { it.id == rule.accountId }) { "Счёт правила не найден" }
        val state = catalogs()
        require(!state.archived(CatalogType.Category, rule.categoryId) || expected?.categoryId == rule.categoryId) { "Выберите действующую категорию правила" }
        require(rule.accountId == null || !state.archived(CatalogType.Account, rule.accountId) || expected?.accountId == rule.accountId) { "Выберите действующий счёт правила" }
        db.classification().insert(rule.event(Instant.now().toEpochMilli()))
    }

    private suspend fun organization() = OrganizationState(
        db.organization().tags(), db.organization().assignments(), db.organization().filters(),
    )

    suspend fun saveTag(name: String, expected: TagEvent?, archived: Boolean) = db.withTransaction {
        val title = name.trim()
        require(title.length in 1..80) { "Введите название тега" }
        val current = organization().tags
        require(expected == null || current.firstOrNull { it.id == expected.id } == expected) { "Тег изменился. Откройте его заново" }
        require(expected != null || !archived)
        require(archived || current.none { !it.archived && it.id != expected?.id && it.name.equals(title, true) }) { "Такой тег уже есть" }
        require(expected == null || expected.name != title || expected.archived != archived) { "Тег не изменился" }
        db.organization().insert(TagEvent(
            id = expected?.id ?: UUID.randomUUID().toString(), name = title, archived = archived,
            recordedAt = Instant.now().toEpochMilli(),
        ))
    }

    suspend fun assignTags(operationId: String, expected: Set<String>, selected: Set<String>) = db.withTransaction {
        val state = organization()
        require(history().any { it.id == operationId && !it.current.cancelled }) { "Операция не найдена или отменена" }
        val previous = state.tagsByOperation()[operationId].orEmpty()
        require(previous == expected) { "Теги изменились. Откройте операцию заново" }
        require(selected.size <= 100)
        val tags = state.tags.associateBy(TagEvent::id)
        require(selected.all { tags[it]?.let { tag -> !tag.archived || it in previous } == true }) { "Выберите действующие теги книги" }
        require(selected != previous) { "Теги не изменились" }
        val timestamp = Instant.now().toEpochMilli()
        for (id in (previous + selected).sorted()) {
            if ((id in previous) != (id in selected)) {
                db.organization().insert(TagAssignment(
                    operationId = operationId, tagId = id, present = id in selected, recordedAt = timestamp,
                ))
            }
        }
    }

    suspend fun saveFilter(name: String, query: JournalQuery, expected: FilterEvent?, archived: Boolean) = db.withTransaction {
        val title = name.trim()
        require(title.length in 1..80) { "Введите название фильтра" }
        val state = organization()
        require(expected == null || state.filters.firstOrNull { it.id == expected.id } == expected) { "Фильтр изменился. Откройте его заново" }
        require(expected != null || !archived)
        require(archived || state.filters.none { !it.archived && it.id != expected?.id && it.name.equals(title, true) }) { "Такой фильтр уже есть" }
        require(query.accountId == null || dao.accounts().any { it.id == query.accountId }) { "Счёт фильтра не найден" }
        require(query.categoryId == null || db.categories().find(query.categoryId) != null) { "Категория фильтра не найдена" }
        require(query.tagId == null || state.tags.any { it.id == query.tagId }) { "Тег фильтра не найден" }
        require(expected == null || expected.name != title || expected.query() != query || expected.archived != archived) { "Фильтр не изменился" }
        db.organization().insert(FilterEvent(
            id = expected?.id ?: UUID.randomUUID().toString(), name = title, textQuery = query.text,
            kind = query.kind?.wireName, categoryId = query.categoryId, accountId = query.accountId, tagId = query.tagId,
            archived = archived, recordedAt = Instant.now().toEpochMilli(),
        ))
    }

    suspend fun addBank(name: String) = db.withTransaction {
        val title = name.trim()
        require(title.length in 1..100) { "Введите название банка" }
        val value = CatalogValue(CatalogType.Bank, UUID.randomUUID().toString(), title)
        catalogs().check(value, null)
        db.banks().insert(value.bank())
        db.catalog().insert(value.event(null, Instant.now().toEpochMilli()))
    }

    suspend fun addCategory(name: String, kind: OperationKind, parentId: String? = null) = db.withTransaction {
        val title = name.trim()
        require(title.length in 1..80) { "Введите название категории" }
        val value = CatalogValue(CatalogType.Category, UUID.randomUUID().toString(), title, parentId = parentId, kind = kind.wireName)
        catalogs().check(value, null)
        db.categories().insert(value.category().toRow())
        db.catalog().insert(value.event(null, Instant.now().toEpochMilli()))
    }

    private suspend fun checkRefundSource(operation: Operation) {
        if (operation.kind != OperationKind.Refund) return
        val source = history().firstOrNull { it.id == operation.refundOf }?.current
        require(source != null && !source.cancelled && source.value.kind == OperationKind.Expense &&
            source.value.fingerprint() == operation.refundVersion) { "Покупка изменилась. Оформите возврат заново" }
    }

    private suspend fun validateCategory(operation: Operation) {
        val expectedKind = if (operation.kind == OperationKind.Refund) OperationKind.Expense else operation.kind
        val selected = operation.parts.map(Allocation::categoryId) + operation.categoryId
        for (id in selected.filterNotNull()) {
            require(db.categories().find(id)?.kind == expectedKind.wireName) {
                "Категория должна соответствовать виду операции"
            }
        }
    }

    override fun close() {
        try {
            db.close()
        } finally {
            key.fill(0)
        }
    }
}
