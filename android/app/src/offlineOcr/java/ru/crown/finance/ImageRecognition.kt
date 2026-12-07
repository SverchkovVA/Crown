package ru.crown.finance

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import ru.crown.finance.ledger.ImageMode
import ru.crown.finance.ledger.ImageRead
import ru.crown.finance.ledger.ImageRow
import ru.crown.finance.ocrprobe.OcrWorkerService
import java.time.LocalDate
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal fun imageRecognitionAvailable() = true

internal suspend fun recognizeImage(context: Context, source: Uri, mode: ImageMode): ImageRead =
    withTimeout(22_000) {
        withContext(Dispatchers.IO) {
            val descriptor = requireNotNull(context.contentResolver.openFileDescriptor(source, "r")) {
                "Не удалось прочитать изображение"
            }
            descriptor.use { recognizeImageDescriptor(context, it, mode) }
        }
    }

internal suspend fun recognizeImageDescriptor(context: Context, file: ParcelFileDescriptor, mode: ImageMode): ImageRead =
    withTimeout(22_000) { withContext(Dispatchers.Main.immediate) { readInWorker(context, file, mode) } }

private suspend fun readInWorker(context: Context, file: ParcelFileDescriptor, mode: ImageMode): ImageRead {
    var bound: ServiceConnection? = null
    try {
        return suspendCancellableCoroutine { continuation ->
            fun fail(message: String) {
                if (continuation.isActive) continuation.resumeWithException(IllegalStateException(message))
            }
            val callback = Messenger(Handler(Looper.getMainLooper()) { message ->
                if (!continuation.isActive) return@Handler true
                when (message.what) {
                    OcrWorkerService.RESULT -> try {
                        continuation.resume(parseResult(mode, message.data))
                    } catch (_: Exception) {
                        fail("Распознавание вернуло неполный результат")
                    }
                    OcrWorkerService.REJECTED -> fail("Не удалось распознать PNG или JPEG. Проверьте формат и размер снимка.")
                }
                true
            })
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    if (!continuation.isActive) return
                    try {
                        val message = Message.obtain(null, OcrWorkerService.RUN, if (mode == ImageMode.History) 1 else 0, LocalDate.now().year)
                        message.replyTo = callback
                        message.data = Bundle().apply { putParcelable("image", file) }
                        Messenger(binder).send(message)
                    } catch (_: Exception) { fail("Не удалось передать снимок распознаванию") }
                }

                override fun onServiceDisconnected(name: ComponentName) =
                    fail("Распознавание остановилось. Попробуйте меньший снимок.")

                override fun onNullBinding(name: ComponentName) = fail("Распознавание недоступно")
                override fun onBindingDied(name: ComponentName) = fail("Распознавание остановилось")
            }
            if (context.bindService(Intent(context, OcrWorkerService::class.java), connection, Context.BIND_AUTO_CREATE)) {
                bound = connection
            } else fail("Не удалось запустить распознавание")
        }
    } finally {
        bound?.let(context::unbindService)
    }
}

private fun parseResult(mode: ImageMode, data: Bundle): ImageRead {
    val sha = requireNotNull(data.getString("sha")).also { require(it.matches(Regex("[0-9a-f]{64}"))) }
    val width = data.getInt("width")
    val height = data.getInt("height")
    require(width in 1..10000 && height in 1..10000 && width.toLong() * height <= 8_000_000)
    val preview = requireNotNull(data.getByteArray("preview")).also { require(it.size in 1..300_000) }
    @Suppress("DEPRECATION")
    val values = requireNotNull(data.getParcelableArrayList<Bundle>("rows")).also { require(it.size <= 200) }
    val rows = values.mapIndexed { index, value ->
        val bounds = requireNotNull(value.getIntArray("bounds")).toList()
        require(bounds.size == 4 && bounds[0] in 0 until bounds[2] && bounds[2] <= width &&
            bounds[1] in 0 until bounds[3] && bounds[3] <= height)
        val minor = value.getLong("minor").takeIf { it > 0 }
        val sign = value.getInt("sign").also { require(it in -1..1) }
        val currency = requireNotNull(value.getString("currency")).also { require(it in setOf("RUB", "USD", "EUR", "CNY", "JPY", "FX")) }
        val date = value.getString("date")?.let(LocalDate::parse)?.also { require(it.year in 1900..9999) }
        ImageRow(index + 1, minor, sign, currency, date, value.getBoolean("defaultCurrency"),
            value.getBoolean("defaultYear"), value.getBoolean("cropped"), value.getBoolean("ambiguous"), bounds)
    }
    return ImageRead(mode, sha, width, height, preview, rows, data.getInt("nonCash").coerceAtLeast(0))
}
