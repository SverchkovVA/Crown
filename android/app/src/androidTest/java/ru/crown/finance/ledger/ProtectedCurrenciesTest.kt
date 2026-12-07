package ru.crown.finance.ledger

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.YearMonth

@RunWith(AndroidJUnit4::class)
class ProtectedCurrenciesTest {
    @Test fun accountsBalanceSeparatelyAndRestoreKeepsCurrency() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sandbox = Files.createTempDirectory(context.cacheDir.toPath(), "currency-proof-").toFile()
        val source = BookRepository(context, File(sandbox, "source"))
        val target = BookRepository(context, File(sandbox, "restored"))
        val today = LocalDate.of(2026, 11, 12)
        val month = YearMonth.from(today)
        val password = "synthetic-book".toCharArray()
        val backupPassword = "synthetic-copy".toCharArray()
        val restoredPassword = "restored-book".toCharArray()
        try {
            source.create("Учебные валюты", password).first.use { book ->
                book.addAccount("Рубли", 10000, today)
                book.addAccount("Доллары", 5250, today, currency = MoneyCurrency.USD)
                book.addAccount("Вторые доллары", 1000, today, currency = MoneyCurrency.USD)
                val rub = book.snapshot(month)
                val usd = book.snapshot(month, MoneyCurrency.USD)
                val rubId = rub.balances.single().account.id
                val usdId = usd.balances.single { it.account.name == "Доллары" }.account.id
                val second = usd.balances.single { it.account.name == "Вторые доллары" }.account.id
                val expense = Operation("usd-expense", OperationKind.Expense, today, usdId, 250, "Долларовый расход")
                book.addOperation(expense)
                book.addOperation(Operation("usd-transfer", OperationKind.Transfer, today, usdId, 500, "Перевод", second, 25))
                val invalidTransfer = Operation("mixed", OperationKind.Transfer, today, usdId, 200, "Ошибка", rubId)
                val invalidRefund = Operation("mixed-refund", OperationKind.Refund, today, rubId, 100, "Ошибка",
                    refundOf = expense.id, refundVersion = expense.fingerprint())
                for (invalid in listOf(invalidTransfer, invalidRefund)) {
                    val failure = runCatching { book.addOperation(invalid) }.exceptionOrNull()
                    assertTrue(failure is IllegalArgumentException)
                }
                assertTrue(runCatching { book.reviseOperation(expense, expense.copy(accountId = rubId)) }.exceptionOrNull() is IllegalArgumentException)
                assertEquals(10000.toBigInteger(), book.snapshot(month).totalMinor)
                val dollars = book.snapshot(month, MoneyCurrency.USD)
                assertEquals(5975.toBigInteger(), dollars.totalMinor)
                assertEquals(275.toBigInteger(), dollars.expenseMinor)
                assertEquals(listOf(MoneyCurrency.RUB, MoneyCurrency.USD), dollars.availableCurrencies)
                assertFalse(dollars.balances.any { it.account.id == rubId })
                val exported = JSONObject(JournalExport(dollars, false, false).encode(JournalFormat.Json).toString(Charsets.UTF_8))
                val operations = exported.getJSONArray("operations")
                assertTrue((0 until operations.length()).all { operations.getJSONObject(it).getString("currency") == "USD" })
                val copy = book.backup(backupPassword)
                try {
                    target.restore(restoredPassword, backupPassword) { ByteArrayInputStream(copy) }.first.use { restored ->
                        assertEquals(10000.toBigInteger(), restored.snapshot(month).totalMinor)
                        assertEquals(dollars, restored.snapshot(month, MoneyCurrency.USD))
                    }
                } finally { copy.fill(0) }
            }
        } finally {
            password.fill(' ')
            backupPassword.fill(' ')
            restoredPassword.fill(' ')
            check(sandbox.canonicalFile.parentFile == context.cacheDir.canonicalFile)
            check(sandbox.deleteRecursively())
        }
    }
}
