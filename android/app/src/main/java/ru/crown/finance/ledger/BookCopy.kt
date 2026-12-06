package ru.crown.finance.ledger

import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

internal val bookCopySignature = "CROWN-LAN-BOOK\u0001".toByteArray(Charsets.US_ASCII)
internal val bookFeeSignature = "CROWN-LAN-BOOK\u0002".toByteArray(Charsets.US_ASCII)
internal const val MAX_BOOK_COPY_BYTES = 8 * 1024 * 1024
private const val MAX_ROWS = 100_000

internal data class CopyCatalogVersion(val type: CatalogType, val entity: String, val version: String)

internal data class CopyOperationVersion(
    val value: Operation,
    val version: String,
    val parent: String?,
    val refundVersion: String?,
    val recordedAt: Instant?,
    val cancelled: Boolean,
)

internal class BookCopy private constructor(
    val sourceBook: String,
    val ledger: BackupLedger,
    val catalog: List<CopyCatalogVersion>,
    val versions: List<CopyOperationVersion>,
) {
    fun saveSourceVersions(db: SupportSQLiteDatabase) {
        db.prepareSyncOrigins(sourceBook)
        db.saveCatalogOrigins(catalog)
        db.saveOperationOrigins(versions)
    }

    companion object {
        fun read(bytes: ByteArray, choices: Map<String, SyncChoice> = emptyMap()): BookCopy {
            require(bytes.size in bookCopySignature.size..MAX_BOOK_COPY_BYTES) { "Недопустимый размер книги" }
            return DataInputStream(ByteArrayInputStream(bytes)).use { readBook(it, choices) }
        }

        private fun readBook(input: DataInputStream, choices: Map<String, SyncChoice>): BookCopy {
            val signature = ByteArray(bookCopySignature.size).also(input::readFully)
            val withFees = signature.contentEquals(bookFeeSignature)
            require(withFees || signature.contentEquals(bookCopySignature)) {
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
                val entry = input.version(currencies, versions, withFees)
                val id = entry.value.id
                val previous = heads.put(id, entry)
                val choice = choices[entry.version]
                require(identifiers.add(entry.version) && previous?.version == entry.parent &&
                    (previous?.cancelled != true || choice != null)) {
                    "Нарушена последовательность версий операции"
                }
                if (choice != null) {
                    require(choice.entity == id && choice.includes(entry.parent) && entry.value.kind != OperationKind.Opening)
                }
                if (previous == null) {
                    require(!entry.cancelled)
                    originals += entry.value
                } else {
                    changes += Revision(entry.value, requireNotNull(entry.recordedAt), entry.cancelled)
                }
                versions[entry.version] = entry
            }
            require(input.read() == -1) { "После книги обнаружены лишние данные" }
            val ledger = BackupLedger(title, accounts, originals, changes, categories, banks = banks)
            ledger.validate(resolutionSlots(versions.values.toList(), choices))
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
    withFees: Boolean,
): CopyOperationVersion {
    val operationId = identifier()
    val version = identifier()
    val parent = optionalIdentifier()
    val flag = readUnsignedByte()
    require(flag in 0..1)
    val time = string(40).takeIf(String::isNotEmpty)?.let(Instant::parse)
    require(time != null || parent == null)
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
    val fee = if (withFees) readLong() else 0L
    val feeCategory = if (withFees) optionalIdentifier() else null
    require((fee != 0L) == (feeCategory != null)) { "У комиссии перевода должна быть расходная категория." }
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
        feeMinor = fee, feeCategoryId = feeCategory,
    )
    return CopyOperationVersion(operation, version, parent, purchaseVersion, time, flag == 1)
}

