package ru.crown.finance.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Switch
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import ru.crown.finance.R
import androidx.compose.ui.unit.dp

@Composable
internal fun ProtectionPage(
    startBackup: () -> Unit,
    openHistory: () -> Unit,
    openCategories: () -> Unit,
    inspectBackup: () -> Unit,
    openPeriods: () -> Unit,
    openBanks: () -> Unit,
    openComputer: () -> Unit,
    openMenu: () -> Unit,
    openSection: (Section) -> Unit,
    hidden: List<Section>,
    replay: () -> Unit,
    changePassword: () -> Unit,
    commands: BookCommands? = null,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        WorkspaceTitle("Настройки")
        GroupLabel("Интерфейс")
        MenuRow("Нижняя панель", R.drawable.ic_operations, "Выбор и порядок вкладок", open = openMenu)
        MenuRow("Пройти обучение", R.drawable.ic_guide, open = replay)
        if (commands?.pairComputer != null) {
            GroupLabel("Устройства")
            MenuRow("Обмен с компьютером", R.drawable.ic_sync, "Подключение, доступ и синхронизация", open = openComputer)
        }
        GroupLabel("Книга")
        MenuRow("Банки", R.drawable.ic_accounts, open = openBanks)
        MenuRow("Категории и бонусы", R.drawable.ic_categories, "Категории, правила, теги и программы лояльности", open = openCategories)
        MenuRow("Периоды", R.drawable.ic_period, open = openPeriods)
        MenuRow("История изменений", R.drawable.ic_history, open = openHistory)
        for (page in hidden.filter { it in listOf(Section.Accounts, Section.Reports) }) {
            MenuRow(page.title, page.icon) { openSection(page) }
        }
        GroupLabel("Защита и копии")
        MenuRow("Сменить парольную фразу", R.drawable.ic_protection, enabled = commands?.busy != true, open = changePassword)
        MenuRow("Создать резервную копию", R.drawable.ic_backup, "С отдельным паролем для восстановления", enabled = commands?.busy != true, open = startBackup)
        MenuRow("Проверить резервную копию", enabled = commands?.busy != true, open = inspectBackup)
        commands?.setPaymentAlerts?.let { change ->
            GroupLabel("Платежи")
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Напоминания на ближайшие 14 дней", Modifier.weight(1f))
                Switch(
                    checked = commands.paymentAlerts, onCheckedChange = change, enabled = !commands.busy,
                    modifier = Modifier.semantics { contentDescription = "Напоминания о платежах" },
                )
            }
        }
        commands?.error?.let { FormError(it) }
    }
}

@Composable
internal fun ComputerPage(commands: BookCommands, back: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionHeading("Обмен с компьютером", back)
        Text("Подключите телефон и компьютер к одной локальной сети.", style = MaterialTheme.typography.bodyMedium)
        commands.pairComputer?.let { open ->
            Button(open, Modifier.fillMaxWidth(), enabled = !commands.busy) { Text("Подключить компьютер") }
        }
        commands.pairingBookId?.let { bookId ->
            ru.crown.finance.pairing.BookPairingPermissions(bookId, !commands.busy, commands.copyForWindows, commands.syncActions)
        }
        commands.inspectTransfer?.let { inspect ->
            OutlinedButton(inspect, Modifier.fillMaxWidth(), enabled = !commands.busy) { Text("Проверить состав книги") }
            commands.transferPreflight?.let { Text(it) }
        }
        commands.error?.let { FormError(it) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BackupForm(commands: BookCommands, close: () -> Unit) {
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var mismatch by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = { if (!commands.busy) close() }) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WorkspaceTitle("Резервная копия")
            Text("Задайте отдельную парольную фразу для копии. Она понадобится при восстановлении.")
            SecretField(password, { password = it }, "Пароль копии", commands.busy)
            SecretField(confirmation, { confirmation = it }, "Повторите пароль копии", commands.busy)
            if (mismatch && password != confirmation) FormError("Пароли копии различаются")
            commands.error?.let { FormError(it) }
            if (commands.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button(
                onClick = {
                    if (password != confirmation) {
                        mismatch = true
                    } else {
                        val secret = password.toCharArray()
                        password = ""
                        confirmation = ""
                        commands.backup(secret)
                    }
                },
                enabled = !commands.busy && password.isNotEmpty() && confirmation.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Выбрать файл для копии") }
        }
    }
}
