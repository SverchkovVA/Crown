package ru.crown.finance.pairing

import android.content.Context
import android.content.Intent

internal fun pairingAction(context: Context): (() -> Unit) = {
    context.startActivity(Intent(context, PairingActivity::class.java))
}
