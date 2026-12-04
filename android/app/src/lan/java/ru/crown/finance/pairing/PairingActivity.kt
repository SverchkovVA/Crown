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
    data object Complete : PairScreen
    data class Failed(val message: String) : PairScreen
}

internal class PairingActivity : ComponentActivity() {
    private var screen by mutableStateOf<PairScreen>(PairScreen.Choose)
    private var connection: PairingConnection? = null
    private var agreement: CompletableDeferred<Unit>? = null
    private var request: Job? = null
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
        setContent {
            CrownTheme {
                Surface(Modifier.fillMaxSize()) {
                    PairingScreen(
                        screen, ::finish, ::openCamera, ::openPictures, ::connect,
                        ::confirm, ::reset,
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
        val link = PairingConnection(invite)
        val localAgreement = CompletableDeferred<Unit>()
        connection = link
        agreement = localAgreement
        screen = PairScreen.Connecting
        request = lifecycleScope.launch {
            try {
                withTimeout(120_000) {
                    val code = withContext(Dispatchers.IO) { link.connect() }
                    screen = PairScreen.Verify(code)
                    localAgreement.await()
                    withContext(Dispatchers.IO) { link.approve() }
                    screen = PairScreen.Complete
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

    private fun confirm() {
        val verify = screen as? PairScreen.Verify ?: return
        screen = verify.copy(approved = true)
        agreement?.complete(Unit)
    }

    private fun reset() {
        connection?.close()
        request?.cancel()
        connection = null
        agreement = null
        request = null
        screen = PairScreen.Choose
    }

    override fun onStop() {
        if (connection != null) reset()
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
    back: () -> Unit,
    camera: () -> Unit,
    pictures: () -> Unit,
    connect: (PairingInvite) -> Unit,
    confirm: () -> Unit,
    reset: () -> Unit,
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
                Text("В Crown на компьютере откройте «Настройки → Подключить телефон» и покажите QR-код.")
                Button(camera) { Text("Сфотографировать QR-код") }
                OutlinedButton(pictures) { Text("Выбрать изображение") }
            }
            PairScreen.Reading -> {
                Text("Читаем QR-код…")
                LinearProgressIndicator()
            }
            is PairScreen.Ready -> {
                Text("Адрес компьютера · ${state.invite.address.hostAddress}")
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
            PairScreen.Complete -> {
                Text("Сопряжение подтверждено", style = MaterialTheme.typography.titleLarge)
                Text("Проверочный сеанс завершён.")
                Button(back) { Text("Готово") }
            }
            is PairScreen.Failed -> {
                FormError(state.message)
                Button(reset) { Text("Выбрать новый QR-код") }
            }
        }
    }
}
