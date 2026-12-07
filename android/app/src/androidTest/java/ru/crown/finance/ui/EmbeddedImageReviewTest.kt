package ru.crown.finance.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.ParcelFileDescriptor
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.crown.finance.MainActivity
import ru.crown.finance.imageRecognitionAvailable
import ru.crown.finance.ledger.*
import ru.crown.finance.recognizeImageDescriptor
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.YearMonth

@RunWith(AndroidJUnit4::class)
class EmbeddedImageReviewTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun localCardRequiresConfirmationAndCannotDuplicateTheEntry() = runBlocking {
        assumeTrue(imageRecognitionAvailable())
        val app = rule.activity.applicationContext
        val scratch = Files.createTempDirectory(app.cacheDir.toPath(), "embedded-ocr-proof-").toFile()
        val source = File(scratch, "card.png")
        val repository = BookRepository(app, File(scratch, "book"))
        val password = "synthetic-image".toCharArray()
        try {
            drawCard(source)
            keepFixture(source, app.noBackupFilesDir, "ocr-card-synthetic.png")
            val image = ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY).use {
                recognizeImageDescriptor(app, it, ImageMode.Card)
            }
            val proposal = image.rows.single()
            assertEquals(57319L, proposal.minor)
            assertEquals(-1, proposal.sign)
            assertEquals(LocalDate.of(2026, 10, 27), proposal.date)
            assertFalse(proposal.cropped)
            var prepared: StatementDocument? = null
            rule.activity.runOnUiThread {
                rule.activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                rule.activity.setContent { CrownTheme {
                    ImageReviewScreen(image, null, { rows -> prepared = image.toStatement(rows) }, {})
                } }
            }
            rule.onNodeWithText("Подготовить строки (0)").assertIsNotEnabled()
            assertNull(prepared)
            rule.onNodeWithContentDescription("Исходный снимок").assertHeightIsEqualTo(156.dp)
            rule.onNodeWithText("Отметить все заполненные строки").performScrollTo().performClick()
            rule.onNodeWithText("Подготовить строки (1)").assertIsDisplayed().assertIsEnabled()
            saveScreen(app.noBackupFilesDir)
            rule.onNodeWithText("Подготовить строки (1)").performClick()
            val document = rule.runOnIdle { requireNotNull(prepared) }
            assertEquals("ocr", document.kind)
            assertEquals(-57319L, document.rows.single().signedMinor)
            assertEquals(digest(source.readBytes()), document.fileHash)

            val date = requireNotNull(proposal.date)
            val month = YearMonth.from(date)
            repository.create("Учебная OCR", password).first.use { book ->
                book.addAccount("Проверочный счёт", 100000, date)
                val before = book.snapshot(month)
                assertEquals(100000.toBigInteger(), before.totalMinor)
                val id = before.balances.single().account.id
                val row = document.rows.single()
                val choice = ImportChoice(row.position, row.proposal(id, document.key(id, row)))
                book.importStatement(document, id, listOf(choice))
                val after = book.snapshot(month)
                assertEquals(42681.toBigInteger(), after.totalMinor)
                assertEquals(ImportStatus.Duplicate, previewStatement(document, after, id).single().status)
                book.importStatement(document, id, listOf(choice))
                assertEquals(after, book.snapshot(month))
                assertEquals(1, after.statementReceipts.size)
            }
        } finally {
            password.fill(' ')
            check(scratch.canonicalFile.parentFile == app.cacheDir.canonicalFile)
            check(scratch.deleteRecursively())
        }
    }

    @Test fun localHistoryFindsSixMoneyRowsAndCanPrepareThemTogether() = runBlocking {
        assumeTrue(imageRecognitionAvailable())
        val app = rule.activity.applicationContext
        val source = Files.createTempFile(app.cacheDir.toPath(), "history-proof-", ".png").toFile()
        try {
            drawHistory(source)
            keepFixture(source, app.noBackupFilesDir, "ocr-history-synthetic.png")
            val image = ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY).use {
                recognizeImageDescriptor(app, it, ImageMode.History)
            }
            assertEquals(6, image.rows.size)
            assertEquals(1, image.nonCash)
            val amounts = image.rows.map { requireNotNull(it.minor) * it.sign }
            assertEquals(listOf(10125L, -2050L, -375L, 4200L, -710L, -990L), amounts)
            assertTrue(image.rows.all { it.date == LocalDate.of(2026, 10, 24) && !it.cropped })
            var prepared: StatementDocument? = null
            rule.activity.runOnUiThread {
                rule.activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                rule.activity.setContent { CrownTheme {
                    ImageReviewScreen(image, null, { rows -> prepared = image.toStatement(rows) }, {})
                } }
            }
            rule.onNodeWithText("Подготовить строки (0)").assertIsNotEnabled()
            rule.onNodeWithText("Отметить все заполненные строки").performScrollTo().performClick()
            rule.onNodeWithText("Подготовить строки (6)").assertIsDisplayed().performClick()
            assertEquals(amounts, rule.runOnIdle { requireNotNull(prepared).rows.map(StatementRow::signedMinor) })
        } finally {
            check(source.canonicalFile.parentFile == app.cacheDir.canonicalFile)
            check(source.delete())
        }
    }

    private fun keepFixture(source: File, root: File, name: String) {
        val directory = File(root, "synthetic-ui-proof").apply { mkdirs() }
        source.copyTo(File(directory, name), overwrite = true)
    }

    private fun drawHistory(file: File) {
        val bitmap = Bitmap.createBitmap(1000, 1700, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 24f }
            canvas.drawText("05:10", 40f, 45f, paint)
            paint.textSize = 40f
            canvas.drawText("История операций", 40f, 120f, paint)
            canvas.drawText("24 октября 2026", 40f, 200f, paint)
            listOf("+101,25", "-20,50", "-3,75", "+42,00", "-7,10", "-9,90").forEachIndexed { index, amount ->
                val baseline = 340f + index * 205
                paint.textSize = 32f
                canvas.drawText("Учебная покупка", 40f, baseline, paint)
                paint.textSize = 40f
                canvas.drawText("$amount RUB", 570f, baseline, paint)
            }
            paint.textSize = 28f
            canvas.drawText("+1 бонус", 40f, 1530f, paint)
            assertTrue(file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) })
        } finally { bitmap.recycle() }
    }

    private fun drawCard(file: File) {
        val bitmap = Bitmap.createBitmap(900, 1000, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 36f }
            canvas.drawText("Детали операции", 60f, 130f, paint)
            canvas.drawText("27.10.2026", 60f, 210f, paint)
            paint.textSize = 66f
            canvas.drawText("-573,19 RUB", 180f, 440f, paint)
            assertTrue(file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) })
        } finally { bitmap.recycle() }
    }

    private fun saveScreen(root: File) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        rule.waitUntil(8_000) {
            val sample = automation.takeScreenshot() ?: return@waitUntil false
            try { sample.getPixel(sample.width / 2, sample.height / 2) != Color.BLACK }
            finally { sample.recycle() }
        }
        val screenshot = requireNotNull(automation.takeScreenshot())
        val directory = File(root, "synthetic-ui-proof").apply { mkdirs() }
        try {
            File(directory, "embedded-ocr-review.png").outputStream().use {
                assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { screenshot.recycle() }
    }
}
