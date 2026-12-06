package ru.crown.finance.ledger

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.time.Instant
import java.util.ArrayDeque
import java.util.UUID

private val supportedKinds = setOf(AccountKind.DebitCard, AccountKind.Saving, AccountKind.Cash, AccountKind.Brokerage)

internal fun encodeBookForWindows(bookId: String, data: BackupLedger): ByteArray {
    data.validate()
    require(data.accounts.all { it.kind in supportedKinds && (it.kind != AccountKind.Cash || it.bankId == null) }) {
        "В книге есть вид счёта, который Windows пока не поддерживает."
    }
    require(data.catalogEvents.all { it.created }) { "Перенос истории справочников пока недоступен." }

    val originals = data.operations.map { Revision(it, null) }
    val versions = buildSourceHistory(bookId, originals + data.revisions)
    val currencies = data.accounts.associate { it.id to it.currency }
    val buffer = BookCopyBuffer()
    try {
        DataOutputStream(buffer).use { output ->
            output.write(bookCopySignature)
            output.id(bookId)
            output.string(data.title, 100)
            output.count(data.banks.size)
            for (bank in data.banks) {
                output.catalogId(bookId, "bank", bank.id)
                output.string(bank.name, 100)
            }
            output.count(data.accounts.size)
            for (account in data.accounts) {
                output.catalogId(bookId, "account", account.id)
                output.string(account.name, 100)
                output.string(account.kind.wireName, 16)
                output.id(account.bankId)
                output.string(account.currency.name, 3)
            }
            output.count(data.categories.size)
            for (category in data.categories) {
                output.catalogId(bookId, "category", category.id)
                output.string(category.name, 80)
                output.string(category.kind.wireName, 7)
                output.id(category.parentId)
            }
            output.count(versions.size)
            for (entry in versions) {
                output.version(entry, requireNotNull(currencies[entry.value.accountId]))
            }
        }
        return buffer.toByteArray()
    } finally {
        buffer.clear()
    }
}

private data class CopySourceVersion(
    val value: Operation,
    val id: String,
    val parent: String?,
    val refundVersion: String?,
    val recordedAt: Instant?,
    val cancelled: Boolean,
)

private fun buildSourceHistory(bookId: String, rows: List<Revision>): List<CopySourceVersion> {
    val result = mutableListOf<CopySourceVersion>()
    val heads = mutableMapOf<String, String>()
    val ordinals = mutableMapOf<String, Int>()
    val knownPurchases = mutableMapOf<Pair<String, String>, String>()
    for (row in rows) {
        val value = row.value
        require(value.feeMinor == 0L) { "Перенос переводов с комиссией пока недоступен." }
        require(value.kind !in categoryKinds + OperationKind.Refund || value.categoryId != null || value.parts.isNotEmpty()) {
            "Для переноса в Windows назначьте категории доходам, расходам и возвратам."
        }
        require(value.parts.all { it.categoryId != null }) { "В книге есть часть операции без категории." }
        val index = ordinals.getOrDefault(value.id, 0)
        ordinals[value.id] = index + 1
        val id = sourceId(bookId, "operation", value.id, index)
        val parent = heads.put(value.id, id)
        if (!row.cancelled && value.kind == OperationKind.Expense) {
            knownPurchases.putIfAbsent(value.id to value.fingerprint(), id)
        }
        result += CopySourceVersion(value, id, parent, null, row.recordedAt, row.cancelled)
    }

    val waiting = mutableMapOf<String, MutableList<String>>()
    val missing = mutableMapOf<String, Int>()
    val ready = ArrayDeque<String>()
    val index = result.associate { raw ->
        val value = raw.value
        val source = value.refundOf?.let { expense ->
            requireNotNull(knownPurchases[expense to requireNotNull(value.refundVersion)]) {
                "Отсутствует версия исходного расхода для возврата."
            }
        }
        val resolved = raw.copy(refundVersion = source)
        val dependencies = listOfNotNull(raw.parent, source).toSet()
        missing[raw.id] = dependencies.size
        if (dependencies.isEmpty()) ready.add(raw.id)
        for (dependency in dependencies) waiting.getOrPut(dependency) { mutableListOf() }.add(raw.id)
        raw.id to resolved
    }
    val ordered = mutableListOf<CopySourceVersion>()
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

private fun DataOutputStream.catalogId(book: String, kind: String, entity: String) {
    id(entity)
    id(sourceId(book, kind, entity, 0))
}

private fun DataOutputStream.version(entry: CopySourceVersion, currency: MoneyCurrency) {
    val value = entry.value
    id(value.id)
    id(entry.id)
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
