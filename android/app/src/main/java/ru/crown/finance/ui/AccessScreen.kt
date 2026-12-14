package ru.crown.finance.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import ru.crown.finance.R
import ru.crown.finance.Workspace

@Composable
internal fun AccessScreen(
    state: Workspace.Access,
    create: (String, CharArray) -> Unit,
    open: (CharArray, Boolean) -> Unit,
    demo: () -> Unit,
    chooseBook: (Int?) -> Unit,
    showCreate: () -> Unit,
    chooseBackup: () -> Unit,
    cancelRestore: () -> Unit,
    restore: (CharArray, CharArray) -> Unit,
    cancelInspect: () -> Unit,
    inspect: (CharArray) -> Unit,
    cancelImage: () -> Unit,
    pairComputer: (() -> Unit)? = null,
) {
    if (state.imageBusy) {
        WorkspaceSurface {
            WorkspaceTitle("Распознавание снимка")
            LinearProgressIndicator(Modifier.fillMaxWidth())
            OutlinedButton(cancelImage, Modifier.fillMaxWidth()) { Text("Отменить распознавание") }
        }
        return
    }
    if (state.inspectFile != null) {
        BackHandler(enabled = !state.busy, onBack = cancelInspect)
        InspectCopyForm(state, cancelInspect, inspect)
        return
    }
    if (state.restoreFile != null) {
        BackHandler(enabled = !state.busy, onBack = cancelRestore)
        RestoreForm(state, cancelRestore, restore)
        return
    }
    val context = LocalContext.current
    val onboarding = remember(context) {
        context.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
    }
    var guideVisible by rememberSaveable {
        mutableStateOf(!onboarding.getBoolean("first_steps_seen", false))
    }
    LaunchedEffect(onboarding) {
        if (guideVisible) onboarding.edit { putBoolean("first_steps_seen", true) }
    }
    val guide: @Composable () -> Unit = {
        AccessGuide(guideVisible) { guideVisible = !guideVisible }
    }
    val number = state.selected
    if (number == null && !state.creationForm) {
        WorkspaceSurface {
            AccessHeading("Ваши книги")
            state.error?.let { FormError(it) }
            state.message?.let { StatusText(it) }
            state.numbers.forEach { book ->
                Surface(
                    onClick = { chooseBook(book) },
                    enabled = !state.busy,
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(painterResource(R.drawable.ic_protection), null, tint = MaterialTheme.colorScheme.primary)
                        Text("Книга $book", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Icon(painterResource(R.drawable.ic_chevron), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Button(showCreate, Modifier.fillMaxWidth(), enabled = !state.busy) { Text("Новая книга") }
            guide()
            TextButton(chooseBackup, enabled = !state.busy) { Text("Восстановить книгу из копии") }
            pairComputer?.let { action ->
                TextButton(action, enabled = !state.busy) { Text("Подключить компьютер") }
            }
            TextButton(demo, enabled = !state.busy) { Text("Учебная книга") }
        }
        return
    }
    key(number) {
        BookAccessForm(state, number, create, open, demo, chooseBackup, pairComputer, guide) {
            chooseBook(null)
        }
    }
}

@Composable
private fun AccessHeading(title: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(R.drawable.ic_crown), "Crown", Modifier.size(40.dp), tint = Color.Unspecified)
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun AccessGuide(expanded: Boolean, toggle: () -> Unit) {
    if (expanded) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Первые шаги",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f).semantics { heading() },
                    )
                    TextButton(toggle) { Text("Готово") }
                }
                Text("1. Создайте книгу или откройте учебную.")
                Text("2. Добавьте счёт в разделе «Счета».")
                Text("3. Запишите доход или расход в «Операциях».")
            }
        }
    } else {
        TextButton(toggle) { Text("Первые шаги") }
    }
}

@Composable
private fun BookAccessForm(
    state: Workspace.Access,
    number: Int?,
    create: (String, CharArray) -> Unit,
    open: (CharArray, Boolean) -> Unit,
    demo: () -> Unit,
    chooseBackup: () -> Unit,
    pairComputer: (() -> Unit)?,
    guide: @Composable () -> Unit,
    listBooks: () -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var recovery by remember { mutableStateOf(false) }
    var mismatch by remember { mutableStateOf(false) }
    val opening = number != null
    var accessStep by remember { mutableStateOf(false) }
    fun backToName() {
        secret = ""
        confirmation = ""
        mismatch = false
        accessStep = false
    }
    BackHandler(enabled = !state.busy && (accessStep || state.creating || state.numbers.size > 1)) {
        if (accessStep) backToName() else listBooks()
    }
    if (!opening && !accessStep) {
        WorkspaceSurface {
            AccessHeading("Новая книга")
            WizardStep(1, "Название книги")
            Text("Книга будет храниться на этом устройстве. Для каждой книги нужен свой пароль.")
            Entry(title, { title = it.take(100) }, "Название книги", state.busy)
            state.error?.let { FormError(it) }
            state.message?.let { StatusText(it) }
            Button({ accessStep = true }, Modifier.fillMaxWidth(), enabled = !state.busy && title.isNotBlank()) {
                Text("Далее")
            }
            if (state.numbers.isEmpty()) {
                guide()
                pairComputer?.let { action ->
                    TextButton(action, enabled = !state.busy) { Text("Подключить компьютер") }
                }
                TextButton(chooseBackup, enabled = !state.busy) { Text("Восстановить книгу из копии") }
                OutlinedButton(demo, Modifier.fillMaxWidth(), enabled = !state.busy) { Text("Учебная книга") }
            } else {
                OutlinedButton(listBooks, Modifier.fillMaxWidth(), enabled = !state.busy) { Text("Все книги") }
            }
        }
        return
    }
    WorkspaceSurface {
        val action = if (opening) "Открыть книгу" else "Создать книгу"
        AccessHeading(if (opening) "Книга $number" else "Новая книга")
        if (!opening) {
            WizardStep(2, "Защита книги")
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text("Выберите уникальную парольную фразу. После создания запишите код восстановления.")
        }
        SecretField(
            secret, {
                secret = it
                mismatch = false
            },
            if (recovery) "Код восстановления CA1" else "Парольная фраза", state.busy,
        )
        if (!opening) {
            SecretField(
                confirmation, {
                    confirmation = it
                    mismatch = false
                },
                "Повторите парольную фразу", state.busy,
            )
        }
        if (mismatch) FormError("Парольные фразы различаются")
        state.error?.let { FormError(it) }
        state.message?.let { StatusText(it) }
        Button(
            onClick = {
                if (!opening && secret != confirmation) {
                    mismatch = true
                } else {
                    val credential = secret.toCharArray()
                    secret = ""
                    confirmation = ""
                    if (opening) open(credential, recovery) else create(title, credential)
                }
            },
            enabled = !state.busy && secret.isNotEmpty() && (opening || (title.isNotBlank() && confirmation.isNotEmpty())),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(action) }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (opening) {
            TextButton(
                onClick = {
                    recovery = !recovery
                    secret = ""
                },
                enabled = !state.busy,
            ) {
                Text(if (recovery) "Ввести парольную фразу" else "Войти по коду восстановления")
            }
        }
        if (opening) {
            OutlinedButton(listBooks, Modifier.fillMaxWidth(), enabled = !state.busy) { Text("Все книги") }
        } else {
            OutlinedButton(::backToName, Modifier.fillMaxWidth(), enabled = !state.busy) { Text("Назад") }
        }
    }
}

@Composable
private fun WizardStep(step: Int, title: String) {
    Text(
        "Шаг " + step + " из 3 · " + title, Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
    )
    LinearProgressIndicator(progress = { step / 3f }, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun InspectCopyForm(state: Workspace.Access, close: () -> Unit, inspect: (CharArray) -> Unit) {
    var secret by remember { mutableStateOf("") }
    WorkspaceSurface {
        WorkspaceTitle("Проверка резервной копии")
        if (state.message != null) {
            StatusText(state.message)
            Button(close, Modifier.fillMaxWidth()) { Text("Готово") }
        } else {
            SecretField(secret, { secret = it }, "Пароль копии", state.busy)
            state.error?.let { FormError(it) }
            Button(
                onClick = {
                    val password = secret.toCharArray()
                    secret = ""
                    inspect(password)
                },
                enabled = !state.busy && secret.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Проверить копию") }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(close, enabled = !state.busy) { Text("Назад") }
        }
    }
}

@Composable
private fun RestoreForm(
    state: Workspace.Access,
    cancel: () -> Unit,
    restore: (CharArray, CharArray) -> Unit,
) {
    var backup by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var mismatch by remember { mutableStateOf(false) }
    WorkspaceSurface {
        WorkspaceTitle("Восстановление книги")
        Text("Из копии будет создана отдельная книга.")
        SecretField(backup, { backup = it }, "Пароль копии", state.busy)
        SecretField(password, { password = it }, "Новая парольная фраза", state.busy)
        SecretField(confirmation, { confirmation = it }, "Повторите новую фразу", state.busy)
        if (mismatch && password != confirmation) FormError("Парольные фразы различаются")
        state.error?.let { FormError(it) }
        Button(
            onClick = {
                if (password != confirmation) {
                    mismatch = true
                } else {
                    val backupSecret = backup.toCharArray()
                    val newSecret = password.toCharArray()
                    backup = ""
                    password = ""
                    confirmation = ""
                    restore(backupSecret, newSecret)
                }
            },
            enabled = !state.busy && backup.isNotEmpty() && password.isNotEmpty() && confirmation.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Восстановить книгу") }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        TextButton(cancel, enabled = !state.busy) { Text("Назад") }
    }
}

@Composable
internal fun StatusText(message: String) {
    Text(
        message, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
internal fun RecoveryScreen(code: String, acknowledge: () -> Unit, newBook: Boolean = false) {
    var saved by remember(code) { mutableStateOf(false) }
    BackHandler { }
    WorkspaceSurface {
        if (newBook) {
            AccessHeading("Новая книга")
            WizardStep(3, "Код восстановления")
        } else {
            WorkspaceTitle("Код восстановления")
        }
        Text("Запишите код. Он позволит открыть книгу на этом устройстве, если вы забудете парольную фразу.")
        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
            Text(
                code, Modifier.fillMaxWidth().padding(16.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
        if (newBook) {
            Row(
                Modifier.fillMaxWidth().toggleable(saved, role = Role.Checkbox, onValueChange = { saved = it }).padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = saved, onCheckedChange = null)
                Text("Я сохранил код отдельно от книги")
            }
        }
        Button(acknowledge, Modifier.fillMaxWidth(), enabled = !newBook || saved) { Text("Записал код") }
    }
}

@Composable
private fun WorkspaceSurface(content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().imePadding()
                .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) { content() }
    }
}

@Composable
internal fun WorkspaceTitle(title: String) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
}

@Composable
internal fun FormError(message: String) {
    Text(
        message, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
internal fun Entry(
    value: String,
    change: (String) -> Unit,
    label: String,
    busy: Boolean,
    keyboard: KeyboardType = KeyboardType.Text,
) {
    val focus = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value, change, Modifier.fillMaxWidth(), label = { Text(label) },
        enabled = !busy, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus(); keyboardController?.hide() }),
    )
}

@Composable
internal fun SecretField(value: String, change: (String) -> Unit, label: String, busy: Boolean) {
    OutlinedTextField(
        value, { change(it.take(1024)) }, Modifier.fillMaxWidth(),
        label = { Text(label) }, enabled = !busy, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
}
