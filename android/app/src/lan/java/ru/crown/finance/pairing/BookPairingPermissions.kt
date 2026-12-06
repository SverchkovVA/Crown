package ru.crown.finance.pairing

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
internal fun BookPairingPermissions(
    bookId: String, enabled: Boolean, copyForWindows: (suspend (String) -> Pair<String, ByteArray>)?,
) {
    val context = LocalContext.current.applicationContext
    val registry = remember(context) { TrustedComputers(context) }
    val scope = rememberCoroutineScope()
    var permissions by remember(bookId) { mutableStateOf<Map<PairedComputer, Boolean>?>(null) }
    var writing by remember(bookId) { mutableStateOf(false) }
    var error by remember(bookId) { mutableStateOf<String?>(null) }
    var selected by remember(bookId) { mutableStateOf<PairedComputer?>(null) }
    var address by remember(bookId) { mutableStateOf("") }
    var sending by remember(bookId) { mutableStateOf(false) }
    var sent by remember(bookId) { mutableStateOf(false) }
    val active = remember(bookId) { java.util.concurrent.atomic.AtomicReference<PairingConnection?>() }
    DisposableEffect(active) { onDispose { active.getAndSet(null)?.close() } }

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
                    enabled = enabled && !writing && !sending,
                    modifier = Modifier.semantics { contentDescription = "Разрешить доступ · $label" },
                )
            }
            if (allowed && copyForWindows != null) {
                OutlinedButton(
                    onClick = {
                        selected = computer
                        address = ""
                        error = null
                        sent = false
                    },
                    enabled = enabled && !writing && !sending,
                ) { Text("Отправить копию · $label") }
            }
        }
    }
    val target = selected
    if (target != null && copyForWindows != null && list[target] == true) {
        OutlinedTextField(
            address, { address = it.take(21) }, label = { Text("Адрес и порт Windows") },
            enabled = !sending, singleLine = true,
            supportingText = { Text("Оставьте поле пустым для поиска по локальной сети.") },
        )
        OutlinedButton(
            onClick = {
                sending = true
                error = null
                sent = false
                val endpoint = address.trim()
                scope.launch {
                    try {
                        val (title, payload) = copyForWindows(bookId)
                        try {
                            withContext(Dispatchers.IO) {
                                fun allowed() = registry.permissions(bookId).any { (computer, allowed) ->
                                    computer.pin == target.pin && allowed
                                }
                                val found = endpoint.ifEmpty {
                                    findComputer(target) ?: target.addressText()
                                }
                                val desktop = PairedComputer.parse("$found:${target.pin}")
                                check(allowed())
                                PairingConnection(desktop).use { link ->
                                    active.set(link)
                                    try {
                                        link.sendBook(title, payload, ::allowed)
                                    } finally {
                                        active.compareAndSet(link, null)
                                    }
                                }
                            }
                            sent = true
                        } finally {
                            payload.fill(0)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (problem: IllegalArgumentException) {
                        error = problem.message ?: "Проверьте адрес и состав книги."
                    } catch (_: Exception) {
                        error = "Сохранение не подтверждено. Проверьте папку новой книги на Windows."
                    } finally {
                        sending = false
                    }
                }
            },
            enabled = enabled && !sending,
        ) { Text(if (sending) "Ожидаем подтверждения Windows…" else "Отправить копию") }
        if (sent) Text("Windows подтвердила сохранение новой книги.")
    }
    error?.let { FormError(it) }
}
