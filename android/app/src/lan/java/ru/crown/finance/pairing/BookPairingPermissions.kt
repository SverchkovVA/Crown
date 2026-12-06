package ru.crown.finance.pairing

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.crown.finance.ui.FormError

@Composable
internal fun BookPairingPermissions(bookId: String, enabled: Boolean) {
    val context = LocalContext.current.applicationContext
    val registry = remember(context) { TrustedComputers(context) }
    val scope = rememberCoroutineScope()
    var permissions by remember(bookId) { mutableStateOf<Map<PairedComputer, Boolean>?>(null) }
    var writing by remember(bookId) { mutableStateOf(false) }
    var error by remember(bookId) { mutableStateOf<String?>(null) }

    LaunchedEffect(bookId, registry) {
        try {
            permissions = withContext(Dispatchers.IO) { registry.permissions(bookId) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Не удалось прочитать разрешения книги."
        }
    }

    val list = permissions.orEmpty()
    if (list.isNotEmpty()) {
        Text("Доступ к открытой книге", style = MaterialTheme.typography.titleLarge)
        for ((computer, allowed) in list) {
            val label = "${computer.address} · ${computer.pin.take(8)}"
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f).padding(end = 12.dp))
                Switch(
                    checked = allowed,
                    onCheckedChange = { replacement ->
                        writing = true
                        error = null
                        scope.launch {
                            try {
                                permissions = withContext(Dispatchers.IO) {
                                    registry.setBookAccess(computer, bookId, replacement)
                                    registry.permissions(bookId)
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                error = "Не удалось изменить доступ к открытой книге."
                            } finally {
                                writing = false
                            }
                        }
                    },
                    enabled = enabled && !writing,
                    modifier = Modifier.semantics { contentDescription = "Разрешить доступ · $label" },
                )
            }
        }
    }
    error?.let { FormError(it) }
}
