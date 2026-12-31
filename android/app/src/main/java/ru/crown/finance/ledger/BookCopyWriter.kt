package ru.crown.finance.ledger

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.ArrayDeque
import java.util.UUID

private val supportedKinds = setOf(
    AccountKind.DebitCard, AccountKind.Saving, AccountKind.Cash, AccountKind.Brokerage,
    AccountKind.Other, AccountKind.CreditCard, AccountKind.Deposit,
)

internal fun encodeBookForWindows(
    bookId: String, data: BackupLedger, origins: SyncOrigins, versions: List<CopyOperationVersion>,
    choices: Map<String, SyncChoice> = emptyMap(),
): ByteArray {
    data.validate(resolutionSlots(versions, choices))
    val unsupported = data.accounts.map { it.kind }.distinct().filterNot { it in supportedKinds }
    require(unsupported.isEmpty()) {
        "Windows пока не поддерживает следующие виды счетов — " + unsupported.joinToString { it.title } + "."
    }
    require(data.accounts.none { it.kind == AccountKind.Cash && it.bankId != null }) {
        "Для обмена с Windows наличные должны быть без привязки к банку."
    }
    require(data.catalogEvents.all { it.created }) { "Перенос истории справочников пока недоступен." }

    val currencies = data.accounts.associate { it.id to it.currency }
    val withFees = versions.any { it.value.feeMinor != 0L }
    val buffer = BookCopyBuffer()
    try {
        DataOutputStream(buffer).use { output ->
            output.write(if (withFees) bookFeeSignature else bookCopySignature)
            output.id(origins.family)
            output.string(data.title, 100)
            output.count(data.banks.size)
            for (bank in data.banks) {
                output.catalogId(bookId, CatalogType.Bank, bank.id, origins)
                output.string(bank.name, 100)
            }
            output.count(data.accounts.size)
            for (account in data.accounts) {
                output.catalogId(bookId, CatalogType.Account, account.id, origins)
                output.string(account.name, 100)
                output.string(account.kind.wireName, 16)
                output.id(account.bankId)
                output.string(account.currency.name, 3)
            }
            output.count(data.categories.size)
            for (category in data.categories) {
                output.catalogId(bookId, CatalogType.Category, category.id, origins)
                output.string(category.name, 80)
                output.string(category.kind.wireName, 7)
                output.id(category.parentId)
            }
            output.count(versions.size)
            for (entry in versions) {
                output.version(entry, requireNotNull(currencies[entry.value.accountId]), withFees)
            }
        }
        return buffer.toByteArray()
    } finally {
        buffer.clear()
    }
}

internal fun Operation.requireWindowsCategories() {
    require(feeMinor == 0L || feeCategoryId != null) {
        "Для обмена с Windows выберите расходную категорию комиссии."
    }
    require(kind !in categoryKinds + OperationKind.Refund || categoryId != null || parts.isNotEmpty()) {
        "Для обмена с Windows выберите категорию дохода, расхода или возврата."
    }
    require(parts.all { it.categoryId != null }) {
        "Для обмена с Windows укажите категорию каждой части операции."
    }
}

internal fun buildSourceHistory(
    bookId: String,
    ledger: BackupLedger,
    origins: SyncOrigins,
): List<CopyOperationVersion> {
    val rows = ledger.operations.map { Revision(it, null) } + ledger.revisions
    val result = mutableListOf<CopyOperationVersion>()
    val heads = mutableMapOf<String, String>()
    val ordinals = mutableMapOf<String, Int>()
    val knownPurchases = mutableMapOf<Pair<String, String>, String>()
    for (row in rows) {
        val value = row.value
        try {
            value.requireWindowsCategories()
        } catch (problem: IllegalArgumentException) {
            val source = if (row.recordedAt == null) "исходная запись" else "исправление"
            throw IllegalArgumentException(
                "В истории операции от ${value.date} есть версия без категории ($source). " +
                    "Обмен требует категорий во всех версиях.",
                problem,
            )
        }
        val index = ordinals.getOrDefault(value.id, 0)
        ordinals[value.id] = index + 1
        val saved = origins.versions[value.id to index]
        val id = saved?.version ?: sourceId(bookId, "operation", value.id, index)
        val parent = heads.put(value.id, id)
        check(saved == null || saved.parent == parent) { "В книге нарушено соответствие версий." }
        if (!row.cancelled && value.kind == OperationKind.Expense) {
            knownPurchases.putIfAbsent(value.id to value.fingerprint(), id)
        }
        result += CopyOperationVersion(value, id, parent, saved?.refund, saved?.recordedAt ?: row.recordedAt, row.cancelled)
    }

    val waiting = mutableMapOf<String, MutableList<String>>()
    val missing = mutableMapOf<String, Int>()
    val ready = ArrayDeque<String>()
    val index = result.associate { raw ->
        val value = raw.value
        val source = raw.refundVersion ?: value.refundOf?.let { expense ->
            requireNotNull(knownPurchases[expense to requireNotNull(value.refundVersion)]) {
                "Отсутствует версия исходного расхода для возврата."
            }
        }
        val resolved = raw.copy(refundVersion = source)
        val dependencies = listOfNotNull(raw.parent, source).toSet()
        missing[raw.version] = dependencies.size
        if (dependencies.isEmpty()) ready.add(raw.version)
        for (dependency in dependencies) waiting.getOrPut(dependency) { mutableListOf() }.add(raw.version)
        raw.version to resolved
    }
    val ordered = mutableListOf<CopyOperationVersion>()
    while (ready.isNotEmpty()) {
        val id = ready.removeFirst()
        ordered.add(index.getValue(id))
        for (next in waiting[id].orEmpty()) {
            val left = missing.getValue(next) - 1
            missing[next] = left
            if (left == 0) ready.add(next)
        }
    }
    require(ordered.size == rows.size) { "В версиях обнаружены циклические ссылки." }
    return ordered
}

private fun sourceId(book: String, kind: String, entity: String, ordinal: Int): String =
    UUID.nameUUIDFromBytes("$book/$kind/$entity/$ordinal".toByteArray(Charsets.US_ASCII)).toString()

internal fun catalogVersion(book: String, type: CatalogType, entity: String, origins: SyncOrigins): String =
    origins.catalog[CatalogKey(type, entity)] ?: sourceId(book, type.wire, entity, 0)

private fun DataOutputStream.catalogId(book: String, type: CatalogType, entity: String, origins: SyncOrigins) {
    id(entity)
    id(catalogVersion(book, type, entity, origins))
}

private fun DataOutputStream.version(entry: CopyOperationVersion, currency: MoneyCurrency, withFees: Boolean) {
    val value = entry.value
    id(value.id)
    id(entry.version)
    id(entry.parent)
    writeByte(if (entry.cancelled) 1 else 0)
    string(entry.recordedAt?.toString().orEmpty(), 40)
    string(value.kind.wireName, 8)
    string(value.date.toString(), 10)
    id(value.accountId)
    string(currency.name, 3)
    writeLong(value.amountMinor)
    string(value.description, 200)
    id(value.destinationId)
    id(value.categoryId)
    count(value.parts.size, 100)
    for (part in value.parts) {
        id(requireNotNull(part.categoryId))
        writeLong(part.amountMinor)
    }
    id(value.refundOf)
    id(entry.refundVersion)
    if (withFees) {
        writeLong(value.feeMinor)
        id(value.feeCategoryId)
    }
}

private fun DataOutputStream.id(value: String?) {
    val identifier = if (value == null) UUID(0, 0) else UUID.fromString(value).also {
        require(it.toString() == value && it != UUID(0, 0)) { "Запись имеет несовместимый идентификатор." }
    }
    writeLong(identifier.mostSignificantBits)
    writeLong(identifier.leastSignificantBits)
}

private fun DataOutputStream.string(value: String, maximum: Int) {
    require(value.length <= maximum)
    val bytes = value.encodeToByteArray(throwOnInvalidSequence = true)
    try {
        writeInt(bytes.size)
        write(bytes)
    } finally {
        bytes.fill(0)
    }
}

private fun DataOutputStream.count(value: Int, maximum: Int = 100_000) {
    require(value in 0..maximum) { "Слишком много записей для одного переноса." }
    writeInt(value)
}

private class BookCopyBuffer : ByteArrayOutputStream() {
    override fun write(b: Int) {
        require(count < MAX_BOOK_COPY_BYTES) { "Книга превышает размер одного переноса." }
        super.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        require(len <= MAX_BOOK_COPY_BYTES - count) { "Книга превышает размер одного переноса." }
        super.write(b, off, len)
    }

    fun clear() {
        buf.fill(0)
        reset()
    }
}

