package ru.crown.finance

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import ru.crown.finance.ledger.REMINDER_DAYS
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class PaymentAlerts(
    context: Context,
    private val clockOverride: Clock? = null,
) {
    private val app = context.applicationContext
    private val notificationManager = app.getSystemService(NotificationManager::class.java)
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private val file = AtomicFile(File(app.noBackupFilesDir, "payment-alert-days-v1"))
    private val clock get() = clockOverride ?: Clock.systemDefaultZone()

    fun enabled(book: Int): Boolean = synchronized(guard) { book in read().books }

    fun update(book: Int, days: Set<LocalDate>?): Unit = synchronized(guard) {
        val previous = read()
        val books = previous.books.toMutableMap()
        val today = LocalDate.now(clock)
        books.replaceAll { _, old -> old.filterTo(mutableSetOf()) { it >= today } }
        if (days == null) books.remove(book) else books[book] = days
        val next = previous.copy(books = books)
        if (next != previous) write(next)
        schedule(next)
        if (next.books.values.none { today in it }) notificationManager.cancel(NOTIFICATION)
    }

    fun rearm(): Unit = synchronized(guard) { schedule(read()) }

    @SuppressLint("MissingPermission") // Permission and the channel are checked at delivery.
    fun deliver(): Unit = synchronized(guard) {
        val previous = read()
        val now = clock.instant()
        val today = LocalDate.now(clock)
        if (due(previous, today, now) && allowed()) {
            val open = PendingIntent.getActivity(
                app, 0, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = Notification.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.ic_history)
                .setContentTitle("Плановые платежи")
                .setContentText("Откройте Crown, чтобы проверить календарь.")
                .setVisibility(Notification.VISIBILITY_SECRET)
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
            // Один идентификатор заменяет предыдущий экземпляр при повторной доставке.
            notificationManager.notify(NOTIFICATION, notification)
            val next = previous.copy(lastDelivered = today)
            write(next)
            schedule(next)
        } else {
            schedule(previous)
        }
    }

    fun allowed(): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        notificationManager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Плановые платежи", NotificationManager.IMPORTANCE_DEFAULT),
        )
        return notificationManager.areNotificationsEnabled() &&
            notificationManager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun schedule(state: AlertDays) {
        val alarm = PendingIntent.getBroadcast(
            app, 0, Intent(app, PaymentAlertReceiver::class.java).setAction(ALARM), PendingIntent.FLAG_IMMUTABLE,
        )
        alarms.cancel(alarm)
        if (!state.hasDays() || !allowed()) return
        val today = LocalDate.now(clock)
        val next = state.books.values.asSequence().flatten().filter { it >= today && it > state.lastDelivered }
            .minOrNull() ?: return
        val after = maxOf(atMorning(next), clock.instant().plusSeconds(1))
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, after.toEpochMilli(), alarm)
    }

    private fun due(state: AlertDays, today: LocalDate, now: Instant) =
        today > state.lastDelivered && now >= atMorning(today) && state.books.values.any { today in it }

    private fun atMorning(day: LocalDate) = day.atTime(LocalTime.of(9, 0)).atZone(clock.zone).toInstant()

    private fun read(): AlertDays {
        if (!file.baseFile.exists()) return AlertDays()
        val bytes = file.openRead().use { it.readNBytesCompat(MAX_BYTES + 1) }
        require(bytes.size in 29..MAX_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        val clear = cipher.doFinal(bytes, 12, bytes.size - 12)
        try {
            return DataInputStream(ByteArrayInputStream(clear)).use { input ->
                require(input.readInt() == 1)
                val last = LocalDate.ofEpochDay(input.readLong())
                val count = input.readInt().also { require(it in 0..MAX_BOOKS) }
                val books = mutableMapOf<Int, Set<LocalDate>>()
                repeat(count) {
                    val number = input.readInt().also { require(it > 0) }
                    val size = input.readInt().also { require(it in 0..REMINDER_DAYS.toInt()) }
                    val days = List(size) { LocalDate.ofEpochDay(input.readLong()) }.toSet()
                    require(days.size == size && books.put(number, days) == null)
                }
                require(input.read() == -1)
                AlertDays(last, books)
            }
        } finally { clear.fill(0) }
    }

    private fun write(state: AlertDays) {
        require(state.books.size <= MAX_BOOKS)
        val clear = ByteArrayOutputStream().apply {
            DataOutputStream(this).use { output ->
                output.writeInt(1)
                output.writeLong(state.lastDelivered.toEpochDay())
                output.writeInt(state.books.size)
                for ((book, days) in state.books.toSortedMap()) {
                    require(days.size <= REMINDER_DAYS)
                    output.writeInt(book)
                    output.writeInt(days.size)
                    days.sorted().forEach { output.writeLong(it.toEpochDay()) }
                }
            }
        }.toByteArray()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = try { cipher.iv + cipher.doFinal(clear) } finally { clear.fill(0) }
        require(encrypted.size <= MAX_BYTES)
        val stream = file.startWrite()
        try {
            stream.write(encrypted)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (store.getKey(KEY, null) as? SecretKey) ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build(),
                )
            }.generateKey()
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < limit) {
            val read = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (read < 0) break
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private data class AlertDays(
        val lastDelivered: LocalDate = LocalDate.MIN,
        val books: Map<Int, Set<LocalDate>> = emptyMap(),
    ) {
        fun hasDays() = books.values.any { it.isNotEmpty() }
    }

    companion object {
        private val guard = Any()
        private const val MAX_BOOKS = 1000
        private const val MAX_BYTES = 128_000
        private const val KEY = "crown-payment-alerts-v1"
        private const val CHANNEL = "payments"
        private const val NOTIFICATION = 710
        const val ALARM = "ru.crown.finance.PAYMENT_ALERT"
    }
}

class PaymentAlertReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action !in setOf(PaymentAlerts.ALARM, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED)) return
        val pending = goAsync()
        worker.execute {
            try {
                val alerts = PaymentAlerts(context)
                if (action == PaymentAlerts.ALARM) alerts.deliver() else alerts.rearm()
            } catch (_: Exception) {
                // При отказе Android или повреждении индекса уведомление не отправляется.
            } finally {
                pending.finish()
            }
        }
    }

    companion object { private val worker = Executors.newSingleThreadExecutor() }
}
