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
import ru.crown.finance.ledger.BookLocations
import ru.crown.finance.ledger.BookRepository
import ru.crown.finance.ledger.CredentialKind
import ru.crown.finance.ledger.MoneyCurrency
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CurrencyJournalTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun addDollarAccountAndSwitchBetweenSeparateJournalTotals() {
        assumeTrue(Build.HARDWARE in listOf("ranchu", "goldfish"))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val locations = BookLocations(context.noBackupFilesDir)
        assumeTrue(locations.numbers().isEmpty())
        val suffix = UUID.randomUUID().toString().take(8)
        val title = "Учебная валюта $suffix"
        val password = "currency-$suffix"
        val repository = BookRepository(context)
        val directory = locations.path(1)
        try {
            runBlocking {
                repository.create(title, password.toCharArray()).first.use {
                    it.addAccount("Учебные рубли", 120000, LocalDate.now())
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                field("Парольная фраза", password)
                rule.onNodeWithText("Открыть книгу").performScrollTo().performClick()
                waitText("Добавить операцию")
                rule.onNodeWithContentDescription("Счета").performClick()
                rule.onNodeWithText("Добавить счёт").performClick()
                field("Название счёта", "Учебные доллары")
                rule.onNodeWithText("Валюта: RUB · Российский рубль").performScrollTo().performClick()
                rule.onNodeWithText("USD · Доллар США").performClick()
                field("Начальный остаток, USD", "50")
                rule.onNode(hasText("Начальный остаток, USD") and hasSetTextAction()).performImeAction()
                rule.onNodeWithText("Сохранить счёт").assertIsDisplayed().performClick()
                waitText("Валюта: USD")
                rule.onNodeWithText("50,00\u00A0USD").assertIsDisplayed()
                rule.onNodeWithText("Импорт выписки").assertDoesNotExist()
                scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
                saveScreen(context, "journal-usd")
                rule.onNodeWithText("Добавить операцию").performClick()
                field("Сумма, USD", "10")
                field("Описание", "Учебная долларовая покупка")
                rule.onNode(hasText("Описание") and hasSetTextAction()).performImeAction()
                rule.onNodeWithText("Сохранить операцию").assertIsDisplayed().performClick()
                waitText("40,00\u00A0USD")
                rule.onNodeWithText("Валюта: USD").performClick()
                rule.onNodeWithText("RUB", substring = false).performClick()
                waitText("Валюта: RUB")
                rule.onNodeWithText("1 200,00\u00A0₽").assertIsDisplayed()
                rule.onNodeWithText("Учебная долларовая покупка").assertDoesNotExist()
                rule.onNodeWithText("Закрыть").performClick()
            }
            runBlocking {
                repository.open(password.toCharArray(), CredentialKind.Password).use {
                    assertEquals(120000.toBigInteger(), it.snapshot(YearMonth.now()).totalMinor)
                    assertEquals(4000.toBigInteger(), it.snapshot(YearMonth.now(), MoneyCurrency.USD).totalMinor)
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

    private fun waitText(text: String) {
        rule.waitUntil(20_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun saveScreen(context: Context, name: String) {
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
            File(output, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }
}
