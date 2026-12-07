package ru.crown.finance.pairing

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import ru.crown.finance.ui.BookSyncActions

@Suppress("UNUSED_PARAMETER")
internal suspend fun watchCopyOffers(activity: ComponentActivity) = Unit

@Suppress("UNUSED_PARAMETER")
internal fun pairingAction(context: Context, allowCopy: Boolean = false): (() -> Unit)? = null

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun BookPairingPermissions(
    bookId: String, enabled: Boolean, copyForWindows: (suspend (String) -> Pair<String, ByteArray>)?,
    syncActions: BookSyncActions?,
) = Unit
