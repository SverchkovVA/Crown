package ru.crown.finance

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import ru.crown.finance.ledger.ImageMode
import ru.crown.finance.ledger.ImageRead

internal fun imageRecognitionAvailable() = false

internal suspend fun recognizeImage(context: Context, source: Uri, mode: ImageMode): ImageRead =
    throw IllegalStateException("Установите сборку Crown с локальным распознаванием")

internal suspend fun recognizeImageDescriptor(context: Context, file: ParcelFileDescriptor, mode: ImageMode): ImageRead =
    throw IllegalStateException("Установите сборку Crown с локальным распознаванием")
