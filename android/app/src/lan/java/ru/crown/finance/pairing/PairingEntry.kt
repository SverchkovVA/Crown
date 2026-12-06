package ru.crown.finance.pairing

import android.content.Context
import android.content.Intent

internal const val EXTRA_RECEIVE_COPY = "ru.crown.finance.RECEIVE_COPY"

internal fun pairingAction(context: Context, allowCopy: Boolean = false): (() -> Unit) = {
    context.startActivity(Intent(context, PairingActivity::class.java).putExtra(EXTRA_RECEIVE_COPY, allowCopy))
}
