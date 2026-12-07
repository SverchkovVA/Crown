package ru.crown.finance.pairing

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import ru.crown.finance.ledger.BookLocations
import ru.crown.finance.ledger.BookRepository
import ru.crown.finance.ui.CrownTheme
import ru.crown.finance.ui.FormError
import ru.crown.finance.ui.RecoveryScreen
import ru.crown.finance.ui.SecretField
import ru.crown.finance.ui.WorkspaceTitle
import java.io.File
import javax.net.ssl.SSLHandshakeException

private sealed interface PairScreen {
    data object Choose : PairScreen
    data object Reading : PairScreen
    data class Ready(val invite: PairingInvite) : PairScreen
    data object Connecting : PairScreen
    data class Verify(val code: String, val approved: Boolean = false) : PairScreen
    data class Retry(
        val computer: PairedComputer,
        val address: String = computer.addressText(),
        val searching: Boolean = true,
        val found: Boolean? = null,
        val edited: Boolean = false,
        val error: String? = null,
    ) : PairScreen
    data class BookOffer(val title: String) : PairScreen
    data object SavingBook : PairScreen
    data object DecliningBook : PairScreen
    data class BookSaved(val recovery: String) : PairScreen
    data object Forgetting : PairScreen
    data class Complete(val phone: String, val registered: Boolean) : PairScreen
    data class Failed(val message: String) : PairScreen
}

internal class PairingActivity : ComponentActivity() {
    private var screen by mutableStateOf<PairScreen>(PairScreen.Choose)
    private val peers by lazy { TrustedComputers(applicationContext) }
    private var computers by mutableStateOf<List<PairedComputer>>(emptyList())
    private var connection: PairingConnection? = null
    private var agreement: CompletableDeferred<Unit>? = null
    private var request: Job? = null
    private var pendingPassword: CharArray? = null
    private var bookApproval: CompletableDeferred<Boolean>? = null
    private var automaticOffer = false
    private val allowCopy get() = intent.getBooleanExtra(EXTRA_RECEIVE_COPY, false)
    private var discovery: Job? = null
    private val photoPath get() = File(cacheDir, "pairing-camera/capture.jpg")
    private val photograph = registerForActivityResult(object : ActivityResultContracts.TakePicture() {
        override fun createIntent(context: Context, input: Uri): Intent =
            super.createIntent(context, input).apply {
                clipData = ClipData.newRawUri("Crown QR", input)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
    }) { written ->
        if (written) {
            readPhoto(photoUri(), removeAfterRead = true)
        } else {
            photoPath.delete()
        }
    }
    private val choosePhoto = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.takeIf { it.scheme == "content" }?.let { readPhoto(it) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        refreshComputers()
        if (savedInstanceState == null) {
            intent.getStringExtra(EXTRA_OFFER_COMPUTER)?.let { offer ->
                intent.removeExtra(EXTRA_OFFER_COMPUTER)
                val target = runCatching { PairedComputer.parse(offer) }.getOrNull()
                if (target != null && computers.any { it.pin == target.pin }) {
                    automaticOffer = true
                    receiveCopy(target, target.addressText())
                }
            }
            intent.getStringExtra(EXTRA_CAMERA_INVITE)?.let { invitation ->
                intent.removeExtra(EXTRA_CAMERA_INVITE)
                screen = try {
                    PairScreen.Ready(PairingInvite.parse(invitation))
                } catch (_: IllegalArgumentException) {
                    PairScreen.Failed("Ссылка Crown повреждена. Покажите новый QR-код на компьютере.")
                }
            }
        }
        setContent {
            CrownTheme {
                Surface(Modifier.fillMaxSize()) {
                    PairingScreen(
                        screen, computers, ::finish, ::openCamera, ::openPictures, ::connect,
                        ::confirm, ::reset, ::openKnown, ::editAddress, ::checkConnection, ::forget,
                        allowCopy, ::receiveCopy, ::confirmCopy, ::declineCopy,
                    )
                }
            }
        }
    }

    private fun photoUri() = FileProvider.getUriForFile(this, "$packageName.pairing-photo", photoPath)

    private fun openCamera() {
        try {
            photoPath.parentFile?.mkdirs()
            photoPath.delete()
            photograph.launch(photoUri())
        } catch (_: Exception) {
            screen = PairScreen.Failed("Камера недоступна. Выберите изображение с QR-кодом.")
        }
    }

    private fun openPictures() {
        try {
            choosePhoto.launch(
                Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("image/*")
                    .putExtra(Intent.EXTRA_LOCAL_ONLY, true),
            )
        } catch (_: Exception) {
            screen = PairScreen.Failed("Не удалось открыть список изображений.")
        }
    }

    private fun readPhoto(uri: Uri, removeAfterRead: Boolean = false) {
        screen = PairScreen.Reading
        request = lifecycleScope.launch {
            try {
                val invite = withContext(Dispatchers.IO) { readPairingInvite(contentResolver, uri) }
                screen = PairScreen.Ready(invite)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                screen = PairScreen.Failed("QR-код Crown не прочитан. Поднесите телефон ближе или выберите другое изображение.")
            } finally {
                if (removeAfterRead) photoPath.delete()
            }
        }
    }

    private fun connect(invite: PairingInvite) {
        if (connection != null) return
        val link = PairingConnection(applicationContext, invite.computer)
        val localAgreement = CompletableDeferred<Unit>()
        connection = link
        agreement = localAgreement
        screen = PairScreen.Connecting
        request = lifecycleScope.launch {
            try {
                withTimeout(120_000) {
                    val code = withContext(Dispatchers.IO) { link.connect(invite.ticket) }
                    screen = PairScreen.Verify(code)
                    localAgreement.await()
                    val fingerprint = withContext(Dispatchers.IO) { link.approve(peers) }
                    refreshComputers()
                    screen = PairScreen.Complete(fingerprint, registered = true)
                }
            } catch (_: TimeoutCancellationException) {
                screen = PairScreen.Failed("Срок приглашения истёк. Покажите новый QR-код на компьютере.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: LocalNetworkUnavailable) {
                screen = PairScreen.Failed(problem.message.orEmpty())
            } catch (_: SSLHandshakeException) {
                screen = PairScreen.Failed("Не удалось подтвердить компьютер по QR-коду. Покажите новый код.")
            } catch (_: Exception) {
                screen = PairScreen.Failed("Не удалось подключиться. Проверьте общую сеть и откройте новый QR-код.")
            } finally {
                link.close()
                if (connection === link) {
                    agreement = null
                    connection = null
                }
            }
        }
    }

    private fun refreshComputers() {
        try {
            computers = peers.computers()
        } catch (_: IllegalArgumentException) {
            screen = PairScreen.Failed("Список доверенных компьютеров повреждён.")
        } catch (_: ClassCastException) {
            screen = PairScreen.Failed("Список доверенных компьютеров повреждён.")
        }
    }

    private fun openKnown(computer: PairedComputer) {
        discovery?.cancel()
        screen = PairScreen.Retry(computer)
        discovery = lifecycleScope.launch {
            val found = try {
                withContext(Dispatchers.IO) { findComputer(applicationContext, computer) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            val active = screen as? PairScreen.Retry ?: return@launch
            if (active.computer.pin == computer.pin) {
                screen = active.copy(
                    address = if (active.edited) active.address else found ?: active.address,
                    searching = false,
                    found = found != null,
                )
            }
        }
    }

    private fun editAddress(value: String) {
        val active = screen as? PairScreen.Retry ?: return
        discovery?.cancel()
        discovery = null
        screen = active.copy(
            address = value.take(21), searching = false, found = null, edited = true, error = null,
        )
    }

    private fun retryState(computer: PairedComputer, address: String): PairScreen.Retry {
        discovery?.cancel()
        discovery = null
        return PairScreen.Retry(computer, address, searching = false, edited = true)
    }

    private fun checkConnection(computer: PairedComputer, address: String) {
        if (connection != null) return
        val retry = retryState(computer, address)
        val target = try {
            PairedComputer.parse("${address.trim()}:${computer.pin}")
        } catch (_: IllegalArgumentException) {
            screen = retry.copy(error = "Введите адрес с портом, который Crown показывает на компьютере.")
            return
        }
        val link = PairingConnection(applicationContext, target)
        connection = link
        screen = PairScreen.Connecting
        request = lifecycleScope.launch {
            try {
                val fingerprint = withContext(Dispatchers.IO) { link.reconnect(peers) }
                refreshComputers()
                screen = PairScreen.Complete(fingerprint, registered = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: LocalNetworkUnavailable) {
                screen = retry.copy(error = problem.message)
            } catch (_: Exception) {
                screen = retry.copy(
                    error = "Связь не подтверждена. На компьютере выберите этот телефон и нажмите «Проверить связь».",
                )
            } finally {
                link.close()
                if (connection === link) connection = null
            }
        }
    }

    private fun receiveCopy(computer: PairedComputer, address: String) {
        if (!allowCopy || connection != null) return
        val retry = retryState(computer, address)
        val target = try {
            PairedComputer.parse("${address.trim()}:${computer.pin}")
        } catch (_: IllegalArgumentException) {
            screen = retry.copy(error = "Введите адрес с портом, который Crown показывает на компьютере.")
            return
        }
        val link = PairingConnection(applicationContext, target)
        val approval = CompletableDeferred<Boolean>()
        connection = link
        bookApproval = approval
        screen = PairScreen.Connecting
        request = lifecycleScope.launch {
            try {
                val title = withContext(Dispatchers.IO) { link.openBookOffer() }
                screen = PairScreen.BookOffer(title)
                if (!withTimeout(100_000) { approval.await() }) {
                    withContext(Dispatchers.IO) { runCatching { link.declineBook() } }
                    if (automaticOffer) finish() else screen = PairScreen.Choose
                    return@launch
                }
                val secret = checkNotNull(pendingPassword)
                pendingPassword = null
                val recovery = try {
                    screen = PairScreen.SavingBook
                    val copy = withContext(Dispatchers.IO) { link.receiveBook(title) }
                    withContext(Dispatchers.IO + NonCancellable) {
                        val locations = BookLocations(noBackupFilesDir)
                        val destination = BookRepository(applicationContext, locations.path(locations.nextNumber()))
                        val (book, code) = destination.receiveCopy(copy, secret)
                        book.close()
                        runCatching { link.confirmBookSaved() }
                        code
                    }
                } finally {
                    secret.fill('\u0000')
                }
                screen = PairScreen.BookSaved(recovery)
            } catch (problem: LocalNetworkUnavailable) {
                screen = retry.copy(error = problem.message)
            } catch (_: TimeoutCancellationException) {
                screen = retry.copy(error = "Время подтверждения истекло. Повторите отправку с компьютера.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                screen = retry.copy(
                    error = "Получение копии не подтверждено. Проверьте список книг перед повторной отправкой.",
                )
            } finally {
                link.close()
                if (connection === link) {
                    pendingPassword?.fill('\u0000')
                    pendingPassword = null
                    connection = null
                    bookApproval = null
                }
            }
        }
    }

    private fun confirmCopy(password: CharArray) {
        val approval = bookApproval
        if (screen !is PairScreen.BookOffer || approval == null || approval.isCompleted) {
            password.fill('\u0000')
            return
        }
        pendingPassword = password
        approval.complete(true)
    }

    private fun declineCopy() {
        val approval = bookApproval
        if (screen !is PairScreen.BookOffer || approval == null || approval.isCompleted) return
        screen = PairScreen.DecliningBook
        approval.complete(false)
    }

    private fun forget(computer: PairedComputer) {

        if (request?.isActive == true) return
        discovery?.cancel()
        discovery = null
        screen = PairScreen.Forgetting
        request = lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { peers.forget(computer) }
                screen = PairScreen.Choose
                refreshComputers()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                screen = PairScreen.Failed("Не удалось удалить доступ на телефоне.")
            }
        }
    }

    private fun confirm() {
        val verify = screen as? PairScreen.Verify ?: return
        screen = verify.copy(approved = true)
        agreement?.complete(Unit)
    }

    private fun reset() {
        connection?.close()
        request?.cancel()
        discovery?.cancel()
        discovery = null
        connection = null
        agreement = null
        bookApproval = null
        pendingPassword?.fill('\u0000')
        pendingPassword = null
        request = null
        screen = PairScreen.Choose
    }

    override fun onStop() {
        if (screen !is PairScreen.SavingBook && (connection != null || discovery?.isActive == true)) reset()
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing) photoPath.delete()
        super.onDestroy()
    }
}

@Composable
private fun PairingScreen(
    state: PairScreen,
    computers: List<PairedComputer>,
    back: () -> Unit,
    camera: () -> Unit,
    pictures: () -> Unit,
    connect: (PairingInvite) -> Unit,
    confirm: () -> Unit,
    reset: () -> Unit,
    openKnown: (PairedComputer) -> Unit,
    editAddress: (String) -> Unit,
    checkConnection: (PairedComputer, String) -> Unit,
    forget: (PairedComputer) -> Unit,
    allowCopy: Boolean,
    receiveCopy: (PairedComputer, String) -> Unit,
    confirmCopy: (CharArray) -> Unit,
    declineCopy: () -> Unit,
) {
    if (state is PairScreen.BookSaved) {
        RecoveryScreen(state.recovery, back)
        return
    }
    BackHandler(enabled = state is PairScreen.SavingBook) {}
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (state !is PairScreen.SavingBook) TextButton(back) { Text("← Назад") }
        WorkspaceTitle("Подключить компьютер")
        when (state) {
            PairScreen.Choose -> {
                Text("В Crown на компьютере откройте «Подключить телефон» и покажите QR-код.")
                Button(camera) { Text("Сфотографировать QR-код") }
                OutlinedButton(pictures) { Text("Выбрать изображение") }
                if (computers.isNotEmpty()) {
                    Text("Доверенные компьютеры", style = MaterialTheme.typography.titleLarge)
                    ConnectionStatus("Нет активного соединения")
                    computers.forEach { computer ->
                        OutlinedButton({ openKnown(computer) }) {
                            Text("${computer.address} · ${computer.pin.take(8)}")
                        }
                    }
                }
            }
            PairScreen.Reading -> {
                Text("Читаем QR-код…")
                LinearProgressIndicator()
            }
            is PairScreen.Ready -> {
                Text("Адрес компьютера · ${state.invite.computer.address}")
                Text("Компьютер и телефон должны быть подключены к одной локальной сети.")
                Button({ connect(state.invite) }) { Text("Подключиться") }
                OutlinedButton(reset) { Text("Выбрать другой QR-код") }
            }
            PairScreen.Connecting -> {
                Text("Подключаемся и проверяем компьютер…")
                LinearProgressIndicator()
                OutlinedButton(reset) { Text("Отменить") }
            }
            is PairScreen.Verify -> {
                Text("Сверьте код на обоих устройствах.")
                Text(
                    state.code.substring(0, 3) + " " + state.code.substring(3),
                    style = MaterialTheme.typography.displaySmall,
                )
                if (state.approved) {
                    Text("Ожидаем подтверждения на компьютере…")
                    LinearProgressIndicator()
                } else {
                    Button(confirm) { Text("Коды совпадают") }
                }
                OutlinedButton(reset) { Text("Отменить") }
            }
            is PairScreen.Retry -> {
                ConnectionStatus(
                    when {
                        state.error != null -> "Связь не подтверждена"
                        state.searching -> "Ищем компьютер…"
                        state.found == true -> "Компьютер найден"
                        state.found == false -> "Компьютер не найден"
                        else -> "Нет активного соединения"
                    },
                )
                Text("Выберите одно и то же действие на телефоне и компьютере.")
                if (state.searching) LinearProgressIndicator()
                OutlinedTextField(
                    state.address, editAddress, label = { Text("Адрес компьютера") },
                    singleLine = true,
                )
                state.error?.let { FormError(it) }
                Button(
                    { checkConnection(state.computer, state.address) },
                    enabled = state.address.isNotBlank(),
                ) {
                    Text("Проверить связь")
                }
                if (allowCopy) {
                    OutlinedButton(
                        { receiveCopy(state.computer, state.address) },
                        enabled = state.address.isNotBlank(),
                    ) { Text("Получить копию") }
                }
                OutlinedButton({ forget(state.computer) }) { Text("Забыть устройство") }
                TextButton(reset) { Text("Все компьютеры") }
            }
            is PairScreen.BookOffer -> {
                Text("Входящая копия книги", style = MaterialTheme.typography.titleLarge)
                Text(state.title)
                ConnectionStatus("Ожидает вашего решения")
                var password by remember { mutableStateOf("") }
                var confirmation by remember { mutableStateOf("") }
                SecretField(password, { password = it }, "Новая парольная фраза", busy = false)
                SecretField(confirmation, { confirmation = it }, "Повторите парольную фразу", busy = false)
                Button(
                    onClick = {
                        confirmCopy(password.toCharArray())
                        password = ""
                        confirmation = ""
                    },
                    enabled = password.isNotEmpty() && password == confirmation,
                ) { Text("Принять и сохранить новую книгу") }
                OutlinedButton(declineCopy) { Text("Отклонить") }
            }
            PairScreen.DecliningBook -> Text("Отклоняем копию…")
            PairScreen.SavingBook -> {
                Text("Получаем и сохраняем книгу…")
                LinearProgressIndicator()
            }
            is PairScreen.BookSaved -> Unit
            PairScreen.Forgetting -> {

                Text("Отзываем доступ на телефоне…")
                LinearProgressIndicator()
            }
            is PairScreen.Complete -> {
                val title = if (state.registered) "Компьютер сохранён" else "Связь подтверждена"
                Text(title, style = MaterialTheme.typography.titleLarge)
                Text("На компьютере это устройство показано как «Телефон · ${state.phone.take(12)}».")
                Button(back) { Text("Готово") }
            }
            is PairScreen.Failed -> {
                FormError(state.message)
                Button(reset) { Text("Выбрать новый QR-код") }
            }
        }
    }
}

@Composable
internal fun ConnectionStatus(text: String) {
    Surface(
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(text, Modifier.padding(horizontal = 10.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge)
    }
}

