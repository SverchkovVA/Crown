package ru.crown.finance.ledger

import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class BookTransferKindsTest {
    private val book = UUID.randomUUID().toString()
    private val origins = SyncOrigins(book)
    private val cash = Account(UUID.randomUUID().toString(), "Кошелёк")
    private val bank = Bank(UUID.randomUUID().toString(), "Банк")

    private fun encode(ledger: BackupLedger) = encodeBookForWindows(
        book, ledger, origins, buildSourceHistory(book, ledger, origins),
    )

    @Test fun extendedKindsWithAndWithoutBankKeepIdentity() {
        assertEquals(AccountKind.Other, cash.kind)
        val kinds = listOf(AccountKind.Other, AccountKind.Deposit, AccountKind.CreditCard)
        for (kind in kinds) for (bankId in listOf(null, bank.id)) {
            val account = cash.copy(bankId = bankId, kind = kind)
            val opening = Operation(
                UUID.randomUUID().toString(), OperationKind.Opening, LocalDate.of(2026, 12, 15),
                account.id, 23500, "",
            )
            val ledger = BackupLedger("Книга", listOf(account), listOf(opening), emptyList(), banks = listOf(bank))
            val bytes = encode(ledger)
            try {
                val restored = BookCopy.read(bytes)
                assertEquals(book, restored.sourceBook)
                assertEquals(listOf(account), restored.ledger.accounts)
                assertEquals(listOf(opening), restored.ledger.operations)
                assertEquals(ledger, syncCatalog(book, origins, ledger, restored))
                val changed = ledger.copy(accounts = listOf(account.copy(kind = AccountKind.DebitCard)))
                assertThrows(IllegalArgumentException::class.java) { syncCatalog(book, origins, changed, restored) }
            } finally {
                bytes.fill(0)
            }
        }
    }

    @Test fun cashWithBankIsRejectedWithoutChangingAccount() {
        val account = cash.copy(kind = AccountKind.Cash, bankId = bank.id)
        val source = BackupLedger("Книга", listOf(account), emptyList(), emptyList(), banks = listOf(bank))
        val error = assertThrows(IllegalArgumentException::class.java) { encode(source) }
        assertTrue(error.message.orEmpty().contains("наличные"))
        assertEquals(account, source.accounts.single())
    }
}
