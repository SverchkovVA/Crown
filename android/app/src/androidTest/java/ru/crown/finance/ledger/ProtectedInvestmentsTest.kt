package ru.crown.finance.ledger

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.YearMonth

@RunWith(AndroidJUnit4::class)
class ProtectedInvestmentsTest {
    @Test fun positionVersionsAndPricesSurviveRestoreWithoutCashPostings() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "investments-proof-").toFile()
        val source = BookRepository(context, File(directory, "source"))
        val target = BookRepository(context, File(directory, "restored"))
        val day = LocalDate.of(2026, 11, 12)
        val month = YearMonth.from(day)
        val password = "synthetic-book".toCharArray()
        val backupPassword = "synthetic-copy".toCharArray()
        val restoredPassword = "synthetic-restored".toCharArray()
        try {
            source.create("Учебный портфель", password).first.use { book ->
                book.addAccount("Учебный брокер", 10000, day, kind = AccountKind.Brokerage)
                book.addAccount("Валютный брокер", 2500, day, kind = AccountKind.Brokerage, currency = MoneyCurrency.USD)
                val rubles = book.snapshot(month)
                val account = rubles.balances.single().account
                val usd = book.snapshot(month, MoneyCurrency.USD).balances.single().account
                val initial = InvestmentPosition(account.id, "TEST", "Учебная акция", SecurityKind.Stock)
                val events = listOf(
                    PositionEvent.Trade("buy", day, 1, TradeKind.Buy, 3, 1000, fee = 1),
                    PositionEvent.Trade("sell", day, 2, TradeKind.Sell, 2, 800),
                )
                val completed = initial.copy(events = events, prices = listOf(PositionPrice.PerUnit(day, 555)))
                book.saveInvestment("rub", initial, null, false)
                val first = book.snapshot(month).investmentVersions.single()
                book.saveInvestment("rub", completed, first, false)
                val second = book.snapshot(month).investmentVersions.last()
                book.saveInvestment("usd", initial.copy(accountId = usd.id), null, false)
                assertEquals(1, book.snapshot(month, MoneyCurrency.USD).investmentVersions.size)

                assertTrue(runCatching { book.saveInvestment("rub", initial, first, false) }.exceptionOrNull() is IllegalArgumentException)
                assertTrue(runCatching { book.saveInvestment("duplicate", completed, null, false) }.exceptionOrNull() is IllegalArgumentException)
                val accountVersion = book.snapshot(month).catalogVersion(CatalogType.Account, account.id)
                assertTrue(runCatching {
                    book.saveCatalog(accountVersion, accountVersion.value.copy(kind = AccountKind.Other.wireName))
                }.exceptionOrNull() is IllegalArgumentException)
                book.saveInvestment("rub", completed, second, true)
                val third = book.snapshot(month).investmentVersions.last()
                book.saveInvestment("rub", completed, third, false)
                val expected = book.snapshot(month)
                assertEquals(rubles.operations, expected.operations)
                assertEquals(rubles.totalMinor, expected.totalMinor)
                assertEquals(4, expected.investmentVersions.size)
                assertEquals(initial, expected.investmentVersions.first().position())
                assertEquals(1L, projectPosition(completed.kind, events, completed.prices, day).quantity)
                val copy = book.backup(backupPassword)
                try {
                    target.restore(restoredPassword, backupPassword) { ByteArrayInputStream(copy) }.first.use { restored ->
                        assertEquals(expected, restored.snapshot(month))
                        assertEquals(1, restored.snapshot(month, MoneyCurrency.USD).investmentVersions.size)
                    }
                } finally { copy.fill(0) }
            }
        } finally {
            password.fill(' ')
            backupPassword.fill(' ')
            restoredPassword.fill(' ')
            check(directory.canonicalFile.parentFile == context.cacheDir.canonicalFile)
            check(directory.deleteRecursively())
        }
    }
}
