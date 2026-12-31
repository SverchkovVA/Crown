package ru.crown.finance

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.crown.finance.ledger.BookLocations
import ru.crown.finance.ledger.BookRepository
import ru.crown.finance.ledger.CredentialKind
import java.io.File
import java.util.UUID
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class PaymentAlertsTest {
    @get:Rule val rule = createEmptyComposeRule()
    @Test fun optInPersistsPerBookAndDeliveryIsGenericAndDeduplicated() {
        assumeTrue(Build.HARDWARE in listOf("ranchu", "goldfish"))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.noBackupFilesDir, "payment-alert-days-v1")
        assumeTrue(!file.exists())
        grantPermission(context)
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone).plusDays(30)
        fun alerts(hour: Int) = PaymentAlerts(context, Clock.fixed(today.atTime(hour, 0).atZone(zone).toInstant(), zone))
        val manager = context.getSystemService(NotificationManager::class.java)
        val before = alerts(8)
        val after = alerts(10)
        fun notices() = manager.activeNotifications.filter { it.notification.channelId == "payments" }

        try {
            assertTrue(before.allowed())
            assertFalse(before.enabled(1))
            before.update(1, setOf(today))
            before.update(2, setOf(today.plusDays(1)))
            assertTrue(after.enabled(1))
            assertTrue(after.enabled(2))
            assertFalse(after.enabled(3))
            assertTrue(file.length() > 28)
            before.deliver()
            assertTrue(notices().isEmpty())

            after.deliver()
            runBlocking { withTimeout(5_000) { while (notices().isEmpty()) delay(50) } }
            val published = notices().single()
            assertEquals("Плановые платежи", published.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals("Откройте Crown, чтобы проверить календарь.", published.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertEquals(Notification.VISIBILITY_SECRET, published.notification.visibility)

            manager.cancel(published.id)
            runBlocking { withTimeout(5_000) { while (notices().isNotEmpty()) delay(50) } }
            after.deliver()
            assertTrue(notices().isEmpty())

            after.update(1, null)
            assertFalse(before.enabled(1))
            assertTrue(before.enabled(2))
            after.update(2, null)
            assertFalse(before.enabled(2))
        } finally {
            before.update(1, null)
            before.update(2, null)
            removeTestIndex(context, file)
        }
    }

    @Test fun settingsPersistAfterLockAndCanBeDisabled() {
        assumeTrue(Build.HARDWARE in listOf("ranchu", "goldfish"))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val locations = BookLocations(context.noBackupFilesDir)
        val index = File(context.noBackupFilesDir, "payment-alert-days-v1")
        assumeTrue(locations.numbers().isEmpty() && !index.exists())
        grantPermission(context)
        val title = "Проверка напоминаний " + UUID.randomUUID().toString().take(8)
        val password = "only-synthetic-" + UUID.randomUUID()
        val repository = BookRepository(context)
        val folder = locations.path(1)
        fun waitText(text: String) = rule.waitUntil(15_000) {
            rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        fun toggleAlerts(enable: Boolean) {
            val control = hasContentDescription("Напоминания о платежах")
            val before = if (enable) isOff() else isOn()
            val after = if (enable) isOn() else isOff()
            rule.onNode(control).performScrollTo().assert(before).assertIsEnabled().performClick()
            rule.waitUntil(15_000) {
                rule.onAllNodes(control and after and isEnabled()).fetchSemanticsNodes().size == 1
            }
            assertEquals(enable, PaymentAlerts(context).enabled(1))
        }
        fun unlock() {
            rule.onNode(hasText("Парольная фраза") and hasSetTextAction())
                .performScrollTo().performTextReplacement(password)
            rule.onNodeWithText("Открыть книгу").performScrollTo().performClick()
            waitText("Добавить счёт")
            rule.onNodeWithContentDescription("Настройки").performClick()
        }

        try {
            runBlocking { repository.create(title, password.toCharArray()).first.close() }
            ActivityScenario.launch(MainActivity::class.java).use {
                unlock()
                toggleAlerts(true)
                rule.onNodeWithText("Закрыть").performClick()
                waitText("Открыть книгу")
                unlock()
                toggleAlerts(false)
            }
        } finally {
            if (folder.exists()) {
                runBlocking {
                    repository.open(password.toCharArray(), CredentialKind.Password).use {
                        check(it.identity.name == title)
                    }
                }
                check(folder.canonicalFile.parentFile == context.noBackupFilesDir.canonicalFile)
                check(folder.deleteRecursively())
            }
            if (index.exists()) {
                PaymentAlerts(context).update(1, null)
                removeTestIndex(context, index)
            }
        }
    }

    private fun removeTestIndex(context: Context, file: File) {
        check(file.canonicalFile.parentFile == context.noBackupFilesDir.canonicalFile)
        if (file.exists()) check(file.delete())
    }

    private fun grantPermission(context: Context) {
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                context.packageName, Manifest.permission.POST_NOTIFICATIONS,
            )
        }
    }
}
