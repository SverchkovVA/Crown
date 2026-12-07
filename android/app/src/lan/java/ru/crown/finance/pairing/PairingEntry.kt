package ru.crown.finance.pairing

import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.IOException

internal const val EXTRA_RECEIVE_COPY = "ru.crown.finance.RECEIVE_COPY"

internal const val EXTRA_OFFER_COMPUTER = "ru.crown.finance.OFFER_COMPUTER"

internal suspend fun watchCopyOffers(activity: ComponentActivity) {
    val registry = TrustedComputers(activity.applicationContext)
    var lastOffer: PairedComputer? = null
    activity.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
        while (isActive) {
            val offer = withContext(Dispatchers.IO) {
                try {
                    registry.computers().firstNotNullOfOrNull { computer ->
                        val address = findComputer(activity, computer, copyOnly = true) ?: return@firstNotNullOfOrNull null
                        val target = PairedComputer.parse("$address:${computer.pin}")
                        if (target == lastOffer) return@firstNotNullOfOrNull null
                        try {
                            PairingConnection(activity.applicationContext, target).use { it.checkBookOffer() }
                            target
                        } catch (_: IOException) {
                            null
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
            if (offer != null) {
                lastOffer = offer
                activity.startActivity(
                    Intent(activity, PairingActivity::class.java)
                        .putExtra(EXTRA_RECEIVE_COPY, true)
                        .putExtra(EXTRA_OFFER_COMPUTER, offer.storedText()),
                )
                // Экран подтверждения приостанавливает список книг.
                delay(1_000)
            }
            delay(3_000)
        }
    }
}

internal fun pairingAction(context: Context, allowCopy: Boolean = false): (() -> Unit) = {
    context.startActivity(Intent(context, PairingActivity::class.java).putExtra(EXTRA_RECEIVE_COPY, allowCopy))
}
