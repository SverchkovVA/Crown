package ru.crown.finance.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.crown.finance.MainActivity
import ru.crown.finance.ledger.*
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class InvestmentJournalTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun addInvestmentBuyAndDatedPriceInRealBook() {
        assumeTrue(Build.HARDWARE in listOf("ranchu", "goldfish"))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val locations = BookLocations(context.noBackupFilesDir)
        assumeTrue(locations.numbers().isEmpty())
        val suffix = UUID.randomUUID().toString().take(8)
        val title = "Учебный портфель $suffix"
        val password = "portfolio-$suffix"
        val repository = BookRepository(context)
        val directory = locations.path(1)
        try {
            runBlocking {
                repository.create(title, password.toCharArray()).first.use {
                    it.addAccount("Учебный брокер", 120000, LocalDate.now(), kind = AccountKind.Brokerage)
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                field("Парольная фраза", password)
                rule.onNodeWithText("Открыть книгу").performScrollTo().performClick()
                waitText("Добавить операцию")
                rule.onNodeWithContentDescription("Отчёты").performClick()
                click("Инвестиции")
                click("Новая позиция")
                field("Код бумаги", "TEST")
                field("Название бумаги", "Учебная акция")
                rule.onNode(hasText("Название бумаги") and hasSetTextAction()).performImeAction()
                rule.onNodeWithText("Сохранить позицию").assertIsDisplayed().performClick()
                waitText("Добавить событие")
                click("Добавить событие")
                field("Количество бумаг", "3")
                field("Сумма сделки, ₽", "10")
                field("Комиссия, ₽", "0,01")
                rule.onNode(hasText("Комиссия, ₽") and hasSetTextAction()).performImeAction()
                rule.onNodeWithText("Сохранить событие").assertIsDisplayed().performClick()
                waitText("Бумаг · 3")
                click("Добавить цену")
                field("Цена за бумагу, ₽", "5,55")
                rule.onNode(hasText("Цена за бумагу, ₽") and hasSetTextAction()).performImeAction()
                rule.onNodeWithText("Сохранить цену").assertIsDisplayed().performClick()
                waitText("Оценка · 16,65\u00A0₽")
                scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
                saveScreen(context)
                rule.onNodeWithText("Закрыть").performClick()
                waitText("Открыть книгу")
            }
            runBlocking {
                repository.open(password.toCharArray(), CredentialKind.Password).use {
                    val snapshot = it.snapshot(YearMonth.now())
                    assertEquals(120000.toBigInteger(), snapshot.totalMinor)
                    assertEquals(3, snapshot.investmentVersions.size)
                    val saved = snapshot.investmentVersions.last().position()
                    assertEquals(1001L, -((saved.events.single() as PositionEvent.Trade).cash().toLong()))
                    assertEquals(555L, (saved.prices.single() as PositionPrice.PerUnit).minor)
                }
            }
        } finally {
            if (directory.exists()) {
                runBlocking {
                    repository.open(password.toCharArray(), CredentialKind.Password).use { check(it.identity.name == title) }
                }
                check(directory.canonicalFile.parentFile == context.noBackupFilesDir.canonicalFile)
                check(directory.deleteRecursively())
            }
        }
    }

    private fun field(label: String, value: String) {
        rule.onNode(hasText(label) and hasSetTextAction()).performScrollTo().performTextReplacement(value)
    }

    private fun click(text: String) {
        rule.onNodeWithText(text).performScrollTo().performClick()
    }

    private fun waitText(text: String) {
        rule.waitUntil(20_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun saveScreen(context: Context) {
        rule.waitForIdle()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        rule.waitUntil(8_000) {
            val frame = automation.takeScreenshot() ?: return@waitUntil false
            try { frame.getPixel(frame.width / 2, frame.height / 2) != Color.BLACK }
            finally { frame.recycle() }
        }
        val bitmap = requireNotNull(automation.takeScreenshot())
        val output = File(context.noBackupFilesDir, "synthetic-ui-proof").apply { mkdirs() }
        try {
            File(output, "investment-position.png").outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }
}
