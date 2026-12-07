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
import ru.crown.finance.ui.BookSyncActions
import ru.crown.finance.ui.money
import ru.crown.finance.ledger.CopyOperationVersion
import ru.crown.finance.ledger.MoneyCurrency
import ru.crown.finance.ledger.OperationKind
import ru.crown.finance.ledger.PendingSyncEntry

@Composable
internal fun BookPairingPermissions(
    bookId: String, enabled: Boolean, copyForWindows: (suspend (String) -> Pair<String, ByteArray>)?,
    syncActions: BookSyncActions?,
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
    var result by remember(bookId) { mutableStateOf<String?>(null) }
    var pending by remember(bookId) { mutableStateOf<List<PendingSyncEntry>?>(null) }
    var position by remember(bookId) { mutableStateOf(0) }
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
        ConnectionStatus(if (sending) "Идёт обмен с компьютером" else "Нет активного соединения")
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
                        result = null
                    },
                    enabled = enabled && !writing && !sending,
                ) { Text("Обмен с компьютером · $label") }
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
        fun start(syncing: Boolean) {
            sending = true
            error = null
            result = null
            val endpoint = address.trim()
            scope.launch {
                val actions = if (syncing) checkNotNull(syncActions) else null
                try {
                    val snapshot = actions?.prepare?.invoke(bookId)
                    val copy = if (snapshot == null) copyForWindows(bookId) else null
                    val payload = snapshot?.payload ?: checkNotNull(copy).second
                    try {
                        result = withContext(Dispatchers.IO) {
                            fun allowed() = registry.permissions(bookId).any { (computer, allowed) ->
                                computer.pin == target.pin && allowed
                            }
                            val found = endpoint.ifEmpty {
                                findComputer(context, target) ?: target.addressText()
                            }
                            val desktop = PairedComputer.parse(found + ":" + target.pin)
                            check(allowed())
                            PairingConnection(context, desktop).use { link ->
                                active.set(link)
                                try {
                                    if (snapshot != null && actions != null) {
                                        link.exchangeVersions(snapshot, ::allowed) { actions.receive(bookId, it) }
                                    } else {
                                        link.sendBook(checkNotNull(copy).first, payload, ::allowed)
                                        "Windows подтвердила сохранение новой книги."
                                    }
                                } finally {
                                    active.compareAndSet(link, null)
                                }
                            }
                        }
                    } finally {
                        payload.fill(0)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (problem: LocalNetworkUnavailable) {
                    error = problem.message
                } catch (problem: IllegalArgumentException) {
                    error = problem.message ?: "Проверьте адрес и состав книги."
                } catch (_: Exception) {
                    error = if (syncing) "Обмен не подтверждён обеими сторонами. Сверьте книги и повторите обмен."
                    else "Сохранение не подтверждено. Проверьте папку новой книги на Windows."
                } finally {
                    sending = false
                }
            }
        }
        if (syncActions != null) {
            OutlinedButton({ start(true) }, enabled = enabled && !sending) { Text("Синхронизировать") }
        }
        OutlinedButton({ start(false) }, enabled = enabled && !sending) { Text("Отправить новую копию") }
    }
    if (syncActions != null) {
        OutlinedButton(
            onClick = {
                sending = true
                error = null
                scope.launch {
                    try {
                        result = syncActions.retry(bookId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        error = "Не удалось обработать отложенные изменения."
                    } finally {
                        sending = false
                    }
                }
            },
            enabled = enabled && !sending,
        ) { Text("Повторить отложенные изменения") }
        OutlinedButton(
            onClick = {
                sending = true
                error = null
                scope.launch {
                    try {
                        pending = syncActions.review(bookId)
                        position = 0
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        error = "Не удалось прочитать отложенные версии."
                    } finally {
                        sending = false
                    }
                }
            },
            enabled = enabled && !sending,
        ) { Text("Посмотреть отложенные изменения") }
    }
    result?.let { Text(it) }
    pending?.let { entries ->
        val entry = entries.getOrNull(position)
        if (entry == null) {
            Text("Отложенных изменений нет.")
        } else {
            Text("Изменение " + (position + 1) + " из " + entries.size, style = MaterialTheme.typography.titleMedium)
            Text(when (entry.reason) {
                "conflict" -> "Конфликт версий"
                "closed" -> "Закрытый период"
                "dependency" -> "Ожидается связанная версия"
                "resolved" -> "Сохранённая версия решённого конфликта"
                else -> "Ограничение журнала"
            })
            Text("В этой книге · " + describeVersion(entry.local, entry.localCurrency, entry.names))
            Text("С другого устройства · " + describeVersion(entry.incoming, entry.incomingCurrency, entry.names))
            val local = entry.local
            if (entry.reason == "conflict" && local != null && syncActions != null) {
                fun select(remote: Boolean) {
                    sending = true
                    error = null
                    scope.launch {
                        try {
                            result = syncActions.choose(bookId, entry.incoming.version, local.version, remote)
                            pending = syncActions.review(bookId)
                            position = 0
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (problem: IllegalArgumentException) {
                            error = problem.message ?: "Не удалось сохранить решение."
                        } catch (_: Exception) {
                            error = "Не удалось сохранить решение."
                        } finally {
                            sending = false
                        }
                    }
                }
                OutlinedButton({ select(false) }, enabled = enabled && !sending) { Text("Оставить свою версию") }
                OutlinedButton({ select(true) }, enabled = enabled && !sending) { Text("Принять входящую версию") }
            }
            Row {
                OutlinedButton({ position-- }, enabled = position > 0) { Text("Назад") }
                OutlinedButton({ position++ }, enabled = position + 1 < entries.size) { Text("Далее") }
            }
        }
    }
    error?.let { FormError(it) }
}

private fun describeVersion(entry: CopyOperationVersion?, currency: MoneyCurrency?, names: Map<String, String>): String {
    if (entry == null || currency == null) return "Операции ещё нет"
    val operation = entry.value
    val kind = if (entry.cancelled) "Отменена" else when (operation.kind) {
        OperationKind.Opening -> "Начальный остаток"
        OperationKind.Income -> "Доход"
        OperationKind.Expense -> "Расход"
        OperationKind.Transfer -> "Перевод"
        OperationKind.Refund -> "Возврат"
    }
    return buildList {
        add(operation.date.toString())
        add(kind)
        add(money(operation.amountMinor, currency = currency))
        add(names[operation.accountId] ?: operation.accountId)
        operation.destinationId?.let { add("на счёт " + (names[it] ?: it)) }
        operation.categoryId?.let { add(names[it] ?: it) }
        operation.parts.forEach { part ->
            add((names[part.categoryId] ?: "Без категории") + " " + money(part.amountMinor, currency = currency))
        }
        if (operation.feeMinor > 0) {
            add("комиссия " + money(operation.feeMinor, currency = currency) + " · " +
                (names[operation.feeCategoryId] ?: "Без категории"))
        }
        if (operation.description.isNotBlank()) add(operation.description)
    }.joinToString(" · ")
}
