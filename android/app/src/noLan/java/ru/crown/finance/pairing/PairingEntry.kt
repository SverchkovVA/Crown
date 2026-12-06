package ru.crown.finance.pairing

import android.content.Context
import androidx.compose.runtime.Composable

@Suppress("UNUSED_PARAMETER")
internal fun pairingAction(context: Context, allowCopy: Boolean = false): (() -> Unit)? = null

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun BookPairingPermissions(bookId: String, enabled: Boolean) = Unit
