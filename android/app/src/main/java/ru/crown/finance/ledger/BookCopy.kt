package ru.crown.finance.ledger

import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

internal val bookCopySignature = "CROWN-LAN-BOOK\u0001".toByteArray(Charsets.US_ASCII)
internal const val MAX_BOOK_COPY_BYTES = 8 * 1024 * 1024
private const val MAX_ROWS = 100_000

internal data class CopyCatalogVersion(val type: CatalogType, val entity: String, val version: String)

internal data class CopyOperationVersion(
    val value: Operation,
    val version: String,
    val parent: String?,
    val refundVersion: String?,
    val recordedAt: Instant,
    val cancelled: Boolean,
)

internal class BookCopy private constructor(
    private val sourceBook: String,
    val ledger: BackupLedger,
    private val catalog: List<CopyCatalogVersion>,
    private val versions: List<CopyOperationVersion>,
) {
    fun saveSourceVersions(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE lan_book_origin (source_book TEXT PRIMARY KEY NOT NULL)")
        db.execSQL(
            """CREATE TABLE lan_catalog_origin (
                source_version TEXT PRIMARY KEY NOT NULL,
                entity_type TEXT NOT NULL, entity_id TEXT NOT NULL, UNIQUE(entity_type, entity_id)
            )""",
        )
        db.execSQL(
            """CREATE TABLE lan_operation_origin (
                source_version TEXT PRIMARY KEY NOT NULL, source_parent TEXT,
                refund_version TEXT, recorded_at TEXT NOT NULL, entity_id TEXT NOT NULL,
                ordinal INTEGER NOT NULL, UNIQUE(entity_id, ordinal),
                FOREIGN KEY(entity_id) REFERENCES ledger_operations(id),
                FOREIGN KEY(source_parent) REFERENCES lan_operation_origin(source_version),
                FOREIGN KEY(refund_version) REFERENCES lan_operation_origin(source_version)
            )""",
        )
        db.execSQL("INSERT INTO lan_book_origin (source_book) VALUES (?)", arrayOf(sourceBook))
        for (entry in catalog) {
            db.execSQL(
                "INSERT INTO lan_catalog_origin (source_version, entity_type, entity_id) VALUES (?, ?, ?)",
                arrayOf(entry.version, entry.type.wire, entry.entity),
            )
        }
        val ordinals = mutableMapOf<String, Int>()
        for (entry in versions) {
            val id = entry.value.id
            val ordinal = ordinals.getOrDefault(id, 0)
            ordinals[id] = ordinal + 1
            db.execSQL(
                """INSERT INTO lan_operation_origin
                    (source_version, source_parent, refund_version, recorded_at, entity_id, ordinal)
                    VALUES (?, ?, ?, ?, ?, ?)""",
                arrayOf<Any?>(entry.version, entry.parent, entry.refundVersion, entry.recordedAt.toString(), id, ordinal),
            )
        }
    }

    companion object {
        fun read(bytes: ByteArray): BookCopy {
            require(bytes.size in bookCopySignature.size..MAX_BOOK_COPY_BYTES) { "Недопустимый размер книги" }
            return DataInputStream(ByteArrayInputStream(bytes)).use(::readBook)
        }

        private fun readBook(input: DataInputStream): BookCopy {
            require(ByteArray(bookCopySignature.size).also(input::readFully).contentEquals(bookCopySignature)) {
                "Формат переноса книги не поддерживается"
            }
            val source = input.identifier()
            val title = input.name(100)
            val catalog = mutableListOf<CopyCatalogVersion>()
            fun entity(type: CatalogType): String {
                val id = input.identifier()
                catalog += CopyCatalogVersion(type, id, input.identifier())
                return id
            }
            val banks = List(input.count()) { Bank(entity(CatalogType.Bank), input.name(100)) }
            val accounts = List(input.count()) {
                Account(
                    id = entity(CatalogType.Account),
                    name = input.name(100),
                    kind = AccountKind.fromWireName(input.string(16)),
                    bankId = input.optionalIdentifier(),
                    currency = MoneyCurrency.fromCode(input.string(3)),
                )
            }
            val categories = List(input.count()) {
                Category(
                    entity(CatalogType.Category), input.name(80),
                    OperationKind.fromWireName(input.string(7)), input.optionalIdentifier(),
                )
            }
            val identifiers = catalog.mapTo(mutableSetOf(), CopyCatalogVersion::version)
            require(identifiers.size == catalog.size)
            val currencies = accounts.associate { it.id to it.currency }
            val versions = mutableMapOf<String, CopyOperationVersion>()
            val heads = mutableMapOf<String, CopyOperationVersion>()
            val originals = mutableListOf<Operation>()
            val changes = mutableListOf<Revision>()
            repeat(input.count()) {
                val entry = input.version(currencies, versions)
                val id = entry.value.id
                val previous = heads.put(id, entry)
                require(identifiers.add(entry.version) && previous?.version == entry.parent && previous?.cancelled != true) {
                    "Нарушена последовательность версий операции"
                }
                if (previous == null) {
                    require(!entry.cancelled)
                    originals += entry.value
                } else {
                    changes += Revision(entry.value, entry.recordedAt, entry.cancelled)
                }
                versions[entry.version] = entry
            }
            require(input.read() == -1) { "После книги обнаружены лишние данные" }
            val ledger = BackupLedger(title, accounts, originals, changes, categories, banks = banks)
            ledger.validate()
            return BookCopy(source, ledger, catalog, versions.values.toList())
        }
    }
}

private fun DataInputStream.count(maximum: Int = MAX_ROWS): Int =
    readInt().also { require(it in 0..maximum && it <= available()) { "Недопустимое число записей" } }

private fun DataInputStream.string(maximum: Int): String =
    ByteArray(count(maximum * 4)).also(::readFully).decodeToString(throwOnInvalidSequence = true)
        .also { require(it.length <= maximum) { "Поле книги слишком длинное" } }

private fun DataInputStream.name(maximum: Int): String =
    string(maximum).also { require(it.isNotBlank() && it == it.trim() && it.none { char -> char < ' ' }) }

private fun DataInputStream.optionalIdentifier(): String? {
    val high = readLong()
    val low = readLong()
    return if (high == 0L && low == 0L) null else UUID(high, low).toString()
}

private fun DataInputStream.identifier(): String =
    requireNotNull(optionalIdentifier()) { "Отсутствует обязательный идентификатор" }

private fun DataInputStream.version(
    currencies: Map<String, MoneyCurrency>,
    versions: Map<String, CopyOperationVersion>,
): CopyOperationVersion {
    val operationId = identifier()
    val version = identifier()
    val parent = optionalIdentifier()
    val flag = readUnsignedByte()
    require(flag in 0..1)
    val time = Instant.parse(string(40))
    val kind = OperationKind.fromWireName(string(8))
    val date = LocalDate.parse(string(10))
    val account = identifier()
    require(currencies[account] == MoneyCurrency.fromCode(string(3))) { "Валюта операции не совпадает с валютой счёта" }
    val amount = readLong()
    val note = string(200)
    require(note.none { it < ' ' && it != '\n' })
    val destination = optionalIdentifier()
    val category = optionalIdentifier()
    val parts = List(count(100)) { Allocation(identifier(), readLong()) }
    val purchase = optionalIdentifier()
    val purchaseVersion = optionalIdentifier()
    require((purchase == null) == (purchaseVersion == null))
    val purchaseHash = purchaseVersion?.let { reference ->
        val source = requireNotNull(versions[reference]) { "Отсутствует версия исходного расхода" }
        require(source.value.id == purchase && source.value.kind == OperationKind.Expense && !source.cancelled)
        source.value.fingerprint()
    }
    val operation = Operation(
        id = operationId, kind = kind, date = date, accountId = account,
        amountMinor = amount, description = note, destinationId = destination,
        categoryId = category, parts = parts, refundOf = purchase, refundVersion = purchaseHash,
    )
    return CopyOperationVersion(operation, version, parent, purchaseVersion, time, flag == 1)
}
