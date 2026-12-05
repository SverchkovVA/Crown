package ru.crown.finance.pairing

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import ru.crown.finance.ui.CrownTheme
import ru.crown.finance.ui.FormError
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
        val edited: Boolean = false,
    ) : PairScreen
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
        setContent {
            CrownTheme {
                Surface(Modifier.fillMaxSize()) {
                    PairingScreen(
                        screen, computers, ::finish, ::openCamera, ::openPictures, ::connect,
                        ::confirm, ::reset, ::openKnown, ::editAddress, ::checkConnection, ::forget,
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
        val link = PairingConnection(invite.computer)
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
                withContext(Dispatchers.IO) { findComputer(computer) }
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
                )
            }
        }
    }

    private fun editAddress(value: String) {
        val active = screen as? PairScreen.Retry ?: return
        screen = active.copy(address = value.take(21), edited = true)
    }

    private fun checkConnection(computer: PairedComputer, address: String) {
        if (connection != null) return
        discovery?.cancel()
        discovery = null
        val target = try {
            PairedComputer.parse("${address.trim()}:${computer.pin}")
        } catch (_: IllegalArgumentException) {
            screen = PairScreen.Failed("Введите адрес с портом, который Crown показывает на компьютере.")
            return
        }
        val link = PairingConnection(target)
        connection = link
        screen = PairScreen.Connecting
        request = lifecycleScope.launch {
            try {
                val fingerprint = withContext(Dispatchers.IO) { link.reconnect(peers) }
                refreshComputers()
                screen = PairScreen.Complete(fingerprint, registered = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                screen = PairScreen.Failed(
                    "Связь не подтверждена. На компьютере выберите этот телефон и нажмите «Проверить связь»."
                )
            } finally {
                link.close()
                if (connection === link) connection = null
            }
        }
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
        request = null
        screen = PairScreen.Choose
    }

    override fun onStop() {
        if (connection != null || discovery?.isActive == true) reset()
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
) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        TextButton(back) { Text("← Назад") }
        WorkspaceTitle("Подключить компьютер")
        when (state) {
            PairScreen.Choose -> {
                Text("В Crown на компьютере откройте «Подключить телефон» и покажите QR-код.")
                Button(camera) { Text("Сфотографировать QR-код") }
                OutlinedButton(pictures) { Text("Выбрать изображение") }
                if (computers.isNotEmpty()) {
                    Text("Доверенные компьютеры", style = MaterialTheme.typography.titleLarge)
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
                Text("На компьютере выберите этот телефон и нажмите «Проверить связь».")
                if (state.searching) {
                    Text("Ищем компьютер в локальной сети…")
                    LinearProgressIndicator()
                }
                OutlinedTextField(
                    state.address, editAddress, label = { Text("Адрес компьютера") },
                    singleLine = true,
                )
                Button(
                    { checkConnection(state.computer, state.address) },
                    enabled = state.address.isNotBlank(),
                ) {
                    Text("Проверить связь")
                }
                OutlinedButton({ forget(state.computer) }) { Text("Забыть устройство") }
                TextButton(reset) { Text("Все компьютеры") }
            }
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
