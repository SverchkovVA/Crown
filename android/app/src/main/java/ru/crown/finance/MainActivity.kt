package ru.crown.finance

import android.Manifest
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.key
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import ru.crown.finance.ledger.BookLocations
import ru.crown.finance.ledger.BookRepository
import ru.crown.finance.ledger.BookSession
import ru.crown.finance.ledger.BookSyncSnapshot
import ru.crown.finance.ledger.PendingSyncEntry
import ru.crown.finance.ui.BookSyncActions
import ru.crown.finance.ledger.CredentialKind
import ru.crown.finance.ledger.DemoRepository
import ru.crown.finance.ledger.LedgerSnapshot
import ru.crown.finance.ledger.MoneyCurrency
import ru.crown.finance.ledger.ImageMode
import ru.crown.finance.ledger.ImageRead
import ru.crown.finance.ledger.ReviewedImageRow
import ru.crown.finance.ledger.toStatement
import ru.crown.finance.ledger.InvestmentPosition
import ru.crown.finance.ledger.InvestmentVersion
import ru.crown.finance.ledger.JournalExport
import ru.crown.finance.ledger.JournalFormat
import ru.crown.finance.ledger.Operation
import ru.crown.finance.ledger.OperationKind
import ru.crown.finance.ledger.ReconciliationPreview
import ru.crown.finance.ledger.StatementDocument
import ru.crown.finance.ledger.ImportChoice
import ru.crown.finance.ledger.AccountKind
import ru.crown.finance.ledger.readStatement
import ru.crown.finance.ledger.paymentReminderDays
import ru.crown.finance.ui.AccessScreen
import ru.crown.finance.ui.BookCommands
import ru.crown.finance.ui.CrownTheme
import ru.crown.finance.ui.FinanceScreen
import ru.crown.finance.ui.RecoveryScreen
import java.time.LocalDate
import java.time.YearMonth

internal sealed interface DemoState {
    data object Loading : DemoState
    data object Failed : DemoState
    data class Ready(val snapshot: LedgerSnapshot) : DemoState
}

internal sealed interface Workspace {
    data class Access(
        val numbers: List<Int>,
        val selected: Int? = numbers.singleOrNull(),
        val creating: Boolean = false,
        val busy: Boolean = false,
        val error: String? = null,
        val message: String? = null,
        val restoreFile: Uri? = null,
        val inspectFile: Uri? = null,
        val imageBusy: Boolean = false,
    ) : Workspace {
        val creationForm get() = creating || numbers.isEmpty()
    }
    data class Demo(val content: DemoState) : Workspace
    data class Book(
        val number: Int,
        val name: String,
        val snapshot: LedgerSnapshot,
        val recoveryCode: String? = null,
        val busy: Boolean = false,
        val error: String? = null,
        val message: String? = null,
        val statement: StatementDocument? = null,
        val image: ImageRead? = null,
        val paymentAlerts: Boolean = false,
        val transferPreflight: String? = null,
        val pairingBookId: String? = null,
        val newBook: Boolean = false,
    ) : Workspace
}

internal enum class OutputFile(
    val fileName: String,
    val mime: String,
    val success: String,
    val preparationFailure: String,
) {
    Backup("Crown-Android.crowncopy", "application/octet-stream", "Зашифрованная копия сохранена", "Не удалось подготовить копию книги"),
    Csv("Crown-Android-operations.csv", "text/csv", "CSV сохранён", "Не удалось подготовить CSV"),
    Json("Crown-Android-operations.json", "application/json", "JSON сохранён", "Не удалось подготовить JSON"),
}

private data class PendingFile(val kind: OutputFile, val bytes: ByteArray)
private data class PendingImage(val number: Int, val value: ImageRead)
private data class ImagePick(val number: Int, val mode: ImageMode)
private data class PendingStatement(val book: Int, val document: StatementDocument)

internal class CrownViewModel(application: Application) : AndroidViewModel(application) {
    private val documents = application.contentResolver
    private val locations = BookLocations(application.noBackupFilesDir)
    private fun repository(number: Int) = BookRepository(getApplication(), locations.path(number))
    private val demo = DemoRepository(application)
    private val alerts = PaymentAlerts(application)
    private var session: BookSession? = null
    private var lockRequested = false
    private var pendingFile: PendingFile? = null
    private var statementPickerBook: Int? = null
    private var imagePick: ImagePick? = null
    private var pendingImage: PendingImage? = null
    private var imageJob: Job? = null
    private var notificationRequestBook: Int? = null
    private var pendingStatement: PendingStatement? = null
    private val mutableState = MutableStateFlow<Workspace>(Workspace.Access(locations.numbers()))
    val state = mutableState.asStateFlow()

    fun showDemo() {
        when (val current = mutableState.value) {
            is Workspace.Access -> if (current.busy) return
            is Workspace.Demo -> if (current.content != DemoState.Failed) return
            is Workspace.Book -> return
        }
        val loading = Workspace.Demo(DemoState.Loading)
        mutableState.value = loading
        viewModelScope.launch {
            val result = try {
                DemoState.Ready(demo.snapshot())
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                DemoState.Failed
            }
            if (mutableState.value === loading) mutableState.value = Workspace.Demo(result)
        }
    }

    fun refreshBookLocations() {
        val current = mutableState.value as? Workspace.Access ?: return
        if (!current.busy) mutableState.value = current.copy(numbers = locations.numbers())
    }

    suspend fun copyForWindows(bookId: String): Pair<String, ByteArray> {
        val book = checkNotNull(session)
        check(book.identity.id == bookId)
        val snapshot = book.copyForWindows()
        if (session !== book) {
            snapshot.fill(0)
            error("Книга закрыта.")
        }
        return book.identity.name to snapshot
    }

    suspend fun prepareSync(bookId: String): BookSyncSnapshot {
        val book = checkNotNull(session)
        check(book.identity.id == bookId)
        val snapshot = book.syncSnapshot()
        if (session !== book) {
            snapshot.payload.fill(0)
            error("Книга закрыта.")
        }
        return snapshot
    }

    suspend fun receiveSync(bookId: String, data: ByteArray): String {
        val book = checkNotNull(session)
        check(book.identity.id == bookId)
        val summary = book.receiveVersions(data)
        refreshSyncedBook(book)
        return summary.message()
    }

    suspend fun inspectPendingSync(bookId: String): List<PendingSyncEntry> {
        val book = checkNotNull(session)
        check(book.identity.id == bookId)
        return book.pendingVersions().takeIf { session === book }.orEmpty()
    }

    suspend fun chooseSync(bookId: String, incoming: String, expected: String, remote: Boolean): String {
        val book = checkNotNull(session)
        check(book.identity.id == bookId)
        val result = book.chooseSyncVersion(incoming, expected, remote)
        refreshSyncedBook(book)
        return result
    }

    suspend fun retrySync(bookId: String): String {
        val book = checkNotNull(session)
        check(book.identity.id == bookId)
        val summary = book.retryVersions()
        refreshSyncedBook(book)
        return summary.message()
    }

    private suspend fun refreshSyncedBook(book: BookSession) = withContext(Dispatchers.Main) {
        val current = mutableState.value as? Workspace.Book ?: return@withContext
        if (session !== book) return@withContext
        val snapshot = book.snapshot(current.snapshot.month, current.snapshot.currency)
        if (session === book && mutableState.value === current) {
            mutableState.value = current.copy(snapshot = snapshot)
        }
    }

    fun chooseBook(number: Int?) {
        val current = mutableState.value as? Workspace.Access ?: return
        if (current.busy || (number != null && number !in current.numbers)) return
        pendingStatement = null
        clearPendingImage()
        mutableState.value = Workspace.Access(current.numbers, selected = number)
    }

    fun showCreateBook() {
        val current = mutableState.value as? Workspace.Access ?: return
        if (current.busy) return
        pendingStatement = null
        clearPendingImage()
        mutableState.value = Workspace.Access(current.numbers, selected = null, creating = true)
    }

    fun create(name: String, password: CharArray) {
        val current = mutableState.value as? Workspace.Access
        if (current == null || current.busy || !current.creationForm) {
            password.fill(' ')
            return
        }
        val number = locations.nextNumber()
        access(number, password, "Не удалось создать книгу", newBook = true) { repository(number).create(name, password) }
    }

    fun open(password: CharArray, recovery: Boolean) {
        val number = (mutableState.value as? Workspace.Access)?.selected
        if (number == null) {
            password.fill(' ')
            return
        }
        access(number, password, "Не удалось открыть книгу. Проверьте данные доступа и повторите попытку.") {
            val kind = if (recovery) CredentialKind.Recovery else CredentialKind.Password
            repository(number).open(password, kind) to null
        }
    }

    private fun access(
        number: Int,
        credential: CharArray,
        failure: String,
        newBook: Boolean = false,
        unlock: suspend () -> Pair<BookSession, String?>,
    ) {
        val access = mutableState.value as? Workspace.Access
        if (access == null || access.busy) {
            credential.fill(' ')
            return
        }
        mutableState.value = access.copy(busy = true, error = null, message = null)
        lockRequested = false
        viewModelScope.launch {
            var candidate: BookSession? = null
            try {
                val (book, recoveryCode) = unlock()
                candidate = book
                val snapshot = book.snapshot(YearMonth.now())
                val reminders = withContext(Dispatchers.IO) {
                    runCatching {
                        alerts.enabled(number).also { enabled ->
                            if (enabled) alerts.update(number, paymentReminderDays(snapshot, LocalDate.now()))
                        }
                    }
                }
                if (lockRequested && recoveryCode == null) {
                    mutableState.value = Workspace.Access(locations.numbers(), selected = number)
                } else {
                    session = book
                    candidate = null
                    val statement = pendingStatement?.takeIf { it.book == number }
                    val image = pendingImage?.takeIf { it.number == number }
                    mutableState.value = Workspace.Book(
                        number, book.identity.name, snapshot, recoveryCode, statement = statement?.document, image = image?.value,
                        paymentAlerts = reminders.getOrDefault(false),
                        pairingBookId = book.identity.id,
                        newBook = newBook,
                        error = "Не удалось обновить напоминания о платежах".takeIf { reminders.isFailure },
                    )
                    if (statement != null) pendingStatement = null
                    if (image != null) pendingImage = null
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                val numbers = locations.numbers()
                val published = number !in access.numbers && number in numbers
                mutableState.value = if (published) {
                    Workspace.Access(numbers, selected = number, error = failure)
                } else {
                    access.copy(numbers = numbers, busy = false, error = failure)
                }
            } catch (_: LinkageError) {
                val numbers = locations.numbers()
                mutableState.value = Workspace.Access(numbers, selected = number.takeIf { it in numbers },
                    error = "Недоступно шифрованное хранилище")
            } finally {
                candidate?.close()
                credential.fill(' ')
            }
        }
    }

    fun fileManagerError(error: String) {
        when (val current = mutableState.value) {
            is Workspace.Access -> mutableState.value = current.copy(error = error)
            is Workspace.Book -> mutableState.value = current.copy(error = error)
            else -> Unit
        }
    }

    fun setRestoreFile(file: Uri?) {
        val state = mutableState.value as? Workspace.Access ?: return
        if (state.busy || (file != null && file.scheme != "content")) return
        mutableState.value = state.copy(restoreFile = file, error = null, message = null)
    }

    fun restore(backupPassword: CharArray, newPassword: CharArray) {
        val current = mutableState.value as? Workspace.Access
        val file = current?.restoreFile
        if (file == null || current.busy) {
            backupPassword.fill(' ')
            newPassword.fill(' ')
            return
        }
        val number = locations.nextNumber()
        access(number, newPassword, "Не удалось восстановить книгу. Проверьте файл и пароль копии.") {
            try {
                repository(number).restore(newPassword, backupPassword) { checkNotNull(documents.openInputStream(file)) }
            } finally {
                backupPassword.fill(' ')
            }
        }
    }

    fun beginImagePicker(mode: ImageMode): Boolean {
        val current = mutableState.value as? Workspace.Book ?: return false
        if (!imageRecognitionAvailable() || current.busy || current.snapshot.currency != MoneyCurrency.RUB || imagePick != null) return false
        imagePick = ImagePick(current.number, mode)
        return true
    }

    fun setImageFile(file: Uri?) {
        val pick = imagePick ?: return
        imagePick = null
        if (file == null || file.scheme != "content") return
        if ((mutableState.value as? Workspace.Book)?.number == pick.number) closeBook(background = true)
        val current = mutableState.value as? Workspace.Access ?: return
        if (current.busy || current.selected != pick.number) return
        clearPendingImage()
        pendingStatement = null
        mutableState.value = current.copy(busy = true, imageBusy = true, message = null, error = null)
        imageJob = viewModelScope.launch {
            try {
                val image = recognizeImage(getApplication(), file, pick.mode)
                if (image.rows.isEmpty()) {
                    image.previewJpeg.fill(0)
                    mutableState.value = current.copy(error = "Денежные строки не найдены. Выберите полный снимок.")
                } else {
                    pendingImage = PendingImage(pick.number, image)
                    mutableState.value = current.copy(message = "Снимок распознан. Откройте книгу для проверки полей.")
                }
            } catch (_: TimeoutCancellationException) {
                mutableState.value = current.copy(error = "Распознавание заняло слишком много времени. Попробуйте меньший снимок.")
            } catch (cancelled: CancellationException) {
                mutableState.value = current
                throw cancelled
            } catch (failure: IllegalStateException) {
                mutableState.value = current.copy(error = failure.message)
            } catch (_: Exception) {
                mutableState.value = current.copy(error = "Не удалось прочитать снимок")
            } finally {
                imageJob = null
            }
        }
    }

    fun cancelImageRecognition() { imageJob?.cancel() }

    fun reviewImage(rows: List<ReviewedImageRow>) {
        val book = mutableState.value as? Workspace.Book ?: return
        val image = book.image ?: return
        if (book.busy || book.snapshot.currency != MoneyCurrency.RUB) return
        try {
            val statement = image.toStatement(rows)
            image.previewJpeg.fill(0)
            mutableState.value = book.copy(image = null, statement = statement, error = null, message = null)
        } catch (failure: IllegalArgumentException) {
            mutableState.value = book.copy(error = failure.message ?: "Проверьте выбранные строки")
        }
    }

    fun dismissImage() {
        val book = mutableState.value as? Workspace.Book ?: return
        book.image?.previewJpeg?.fill(0)
        mutableState.value = book.copy(image = null, error = null, message = null)
    }

    private fun clearPendingImage() {
        pendingImage?.value?.previewJpeg?.fill(0)
        pendingImage = null
    }

    fun beginStatementPicker(): Boolean {
        val book = mutableState.value as? Workspace.Book ?: return false
        if (book.busy || book.snapshot.currency != MoneyCurrency.RUB || statementPickerBook != null) return false
        statementPickerBook = book.number
        return true
    }

    fun setStatementFile(file: Uri?) {
        val number = statementPickerBook ?: return
        statementPickerBook = null
        if (file == null || file.scheme != "content") return
        if ((mutableState.value as? Workspace.Book)?.number == number) closeBook(background = true)
        val current = mutableState.value as? Workspace.Access ?: return
        if (current.busy || current.selected != number) return
        pendingStatement = null
        mutableState.value = current.copy(busy = true, message = null, error = null)
        viewModelScope.launch {
            try {
                val statement = withContext(Dispatchers.IO) {
                    checkNotNull(documents.openInputStream(file)).use(::readStatement)
                }
                pendingStatement = PendingStatement(number, statement)
                mutableState.value = current.copy(message = "Выписка загружена. Откройте книгу для проверки строк.", error = null)
            } catch (error: CancellationException) {
                throw error
            } catch (error: IllegalArgumentException) {
                mutableState.value = current.copy(error = error.message ?: "Проверьте формат выписки")
            } catch (_: Exception) {
                mutableState.value = current.copy(error = "Не удалось прочитать выписку")
            }
        }
    }

    fun dismissStatement() {
        val current = mutableState.value as? Workspace.Book ?: return
        if (!current.busy) mutableState.value = current.copy(statement = null, error = null)
    }

    fun importStatement(account: String, choices: List<ImportChoice>) {
        val current = mutableState.value as? Workspace.Book ?: return
        val document = current.statement ?: return
        val month = choices.maxOfOrNull { YearMonth.from(it.operation.date) } ?: current.snapshot.month
        change(saved = {
            val saved = mutableState.value as? Workspace.Book
            if (saved != null) mutableState.value = saved.copy(statement = null, message = if (document.kind == "ocr") "Выбранные строки снимка обработаны" else "Выбранные строки выписки обработаны")
        }) { update(month, activeCurrency) { importStatement(document, account, choices) } }
    }

    fun setInspectFile(file: Uri?) {
        if (file != null && file.scheme != "content") return
        if (file != null && mutableState.value is Workspace.Book) closeBook(background = true)
        val current = mutableState.value as? Workspace.Access ?: return
        if (current.busy) return
        mutableState.value = current.copy(inspectFile = file, error = null, message = null)
    }

    fun inspectBackup(password: CharArray) {
        val current = mutableState.value as? Workspace.Access
        val file = current?.inspectFile
        if (file == null || current.busy) {
            password.fill(' ')
            return
        }
        mutableState.value = current.copy(busy = true, error = null, message = null)
        viewModelScope.launch {
            try {
                val copy = repository(1).inspectBackup(password) { checkNotNull(documents.openInputStream(file)) }
                val totals = "Счета — ${copy.accounts.size}, операции — ${copy.operations.size}, " +
                    "версии изменений — ${copy.revisions.size}, категории — ${copy.categories.size}, " +
                    "теги — ${copy.organization.tags.size}, фильтры — ${copy.organization.filters.size}, " +
                    "правила — ${ru.crown.finance.ledger.currentRules(copy.ruleEvents).size}, " +
                    "бонусные программы — ${copy.bonuses.programs.size}, записи — ${copy.bonuses.entries.size}."
                mutableState.value = current.copy(message = "Копия проверена. $totals", error = null)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                mutableState.value = current.copy(message = null, error = "Не удалось проверить копию. Проверьте файл и пароль.")
            } finally {
                password.fill(' ')
            }
        }
    }

    fun prepareBackup(password: CharArray, chooseDestination: (OutputFile) -> Boolean) =
        prepareFile(OutputFile.Backup, chooseDestination, clear = { password.fill(' ') }) { book ->
            book.backup(password)
        }

    fun prepareExport(preview: JournalExport, format: JournalFormat, chooseDestination: (OutputFile) -> Boolean) {
        val current = mutableState.value as? Workspace.Book ?: return
        if (current.snapshot !== preview.snapshot) return
        val output = when (format) {
            JournalFormat.Csv -> OutputFile.Csv
            JournalFormat.Json -> OutputFile.Json
        }
        prepareFile(output, chooseDestination) { withContext(Dispatchers.IO) { preview.encode(format) } }
    }

    private fun prepareFile(
        output: OutputFile,
        chooseDestination: (OutputFile) -> Boolean,
        clear: () -> Unit = {},
        encode: suspend (BookSession) -> ByteArray,
    ) {
        val current = mutableState.value as? Workspace.Book
        val book = session
        if (current == null || book == null || current.busy || pendingFile != null) {
            clear()
            return
        }
        mutableState.value = current.copy(busy = true, error = null, message = null)
        lockRequested = false
        viewModelScope.launch {
            try {
                val bytes = encode(book)
                mutableState.value = current.copy(error = null, message = null)
                if (lockRequested) {
                    bytes.fill(0)
                } else {
                    pendingFile = PendingFile(output, bytes)
                    if (!chooseDestination(output)) {
                        pendingFile = null
                        bytes.fill(0)
                        mutableState.value = current.copy(error = "Файловый менеджер недоступен")
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                pendingFile?.bytes?.fill(0)
                pendingFile = null
                mutableState.value = current.copy(error = output.preparationFailure)
            } finally {
                clear()
                if (lockRequested) closeBook(background = true)
            }
        }
    }

    fun saveFile(file: Uri?) {
        val pending = pendingFile ?: return
        pendingFile = null
        if (file?.scheme != "content") {
            pending.bytes.fill(0)
            return
        }
        val access = mutableState.value as? Workspace.Access
        if (access != null) mutableState.value = access.copy(busy = true, error = null, message = null)
        viewModelScope.launch {
            var success = false
            try {
                withContext(Dispatchers.IO) {
                    val descriptor = checkNotNull(documents.openFileDescriptor(file, "rw"))
                    ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { stream ->
                        check(descriptor.statSize == 0L)
                        stream.write(pending.bytes)
                        stream.flush()
                        descriptor.fileDescriptor.sync()
                    }
                }
                success = true
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                success = false
            } finally {
                pending.bytes.fill(0)
            }
            val message = pending.kind.success
            val error = "Не удалось записать выбранный файл"
            when (val current = mutableState.value) {
                is Workspace.Access -> mutableState.value = current.copy(
                    busy = false, message = message.takeIf { success }, error = error.takeUnless { success },
                )
                is Workspace.Book -> mutableState.value = current.copy(
                    message = message.takeIf { success }, error = error.takeUnless { success },
                )
                else -> Unit
            }
        }
    }

    fun acknowledgeRecovery() {
        val book = mutableState.value as? Workspace.Book ?: return
        mutableState.value = book.copy(recoveryCode = null)
    }

    fun finishSetup() {
        val book = mutableState.value as? Workspace.Book ?: return
        if (book.recoveryCode == null) mutableState.value = book.copy(newBook = false)
    }

    fun closeBook(background: Boolean = false) {
        when (val current = mutableState.value) {
            is Workspace.Access -> if (current.busy && background) lockRequested = true
            is Workspace.Demo -> if (!background) mutableState.value = Workspace.Access(locations.numbers())
            is Workspace.Book -> {
                if (current.recoveryCode != null && background) return
                if (current.busy) {
                    lockRequested = true
                    return
                }
                current.image?.previewJpeg?.fill(0)
                val previous = session
                session = null
                val numbers = locations.numbers()
                val selected = if (background) current.number else numbers.singleOrNull()
                mutableState.value = Workspace.Access(numbers, selected)
                previous?.close()
            }
        }
    }

    private fun paymentAlertsRequestBook(): Int? =
        (mutableState.value as? Workspace.Book)?.takeUnless { it.busy || it.recoveryCode != null }?.number

    fun requestPaymentAlerts(enabled: Boolean, mustRequestPermission: Boolean, launch: () -> Unit) {
        val number = paymentAlertsRequestBook() ?: return
        if (enabled && mustRequestPermission) {
            if (notificationRequestBook != null) return
            notificationRequestBook = number
            launch()
        } else {
            setPaymentAlerts(number, enabled)
        }
    }

    fun completePaymentAlertPermission(granted: Boolean) {
        val number = notificationRequestBook
        notificationRequestBook = null
        if (number == null || paymentAlertsRequestBook() != number) return
        if (granted) setPaymentAlerts(number, true)
        else fileManagerError("Разрешите уведомления Crown в настройках Android")
    }

    private fun setPaymentAlerts(number: Int, enabled: Boolean) {
        val current = mutableState.value as? Workspace.Book ?: return
        if (current.number != number || current.busy || current.recoveryCode != null) return
        mutableState.value = current.copy(busy = true, error = null, message = null)
        lockRequested = false
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    require(!enabled || alerts.allowed()) { "Разрешите уведомления Crown в настройках Android" }
                    val days = if (enabled) {
                        val rubles = if (current.snapshot.currency == MoneyCurrency.RUB) {
                            current.snapshot
                        } else {
                            requireNotNull(session).snapshot(current.snapshot.month)
                        }
                        paymentReminderDays(rubles, LocalDate.now())
                    } else null
                    alerts.update(number, days)
                }
                mutableState.value = current.copy(
                    paymentAlerts = enabled,
                    message = if (enabled) "Напоминания включены" else "Напоминания выключены",
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: IllegalArgumentException) {
                mutableState.value = current.copy(error = error.message ?: "Не удалось настроить напоминания")
            } catch (_: Exception) {
                mutableState.value = current.copy(error = "Не удалось настроить напоминания")
            } finally {
                if (lockRequested) closeBook(background = true)
            }
        }
    }

    fun clearError() {
        val book = mutableState.value as? Workspace.Book ?: return
        if (book.error != null) mutableState.value = book.copy(error = null)
    }

    private val activeCurrency: MoneyCurrency
        get() = (mutableState.value as? Workspace.Book)?.snapshot?.currency ?: MoneyCurrency.RUB

    fun selectCurrency(currency: MoneyCurrency) {
        val book = mutableState.value as? Workspace.Book ?: return
        if (currency == book.snapshot.currency || currency !in book.snapshot.availableCurrencies) return
        change { snapshot(book.snapshot.month, currency) }
    }

    fun changeMonth(offset: Int) {
        val book = mutableState.value as? Workspace.Book ?: return
        val month = book.snapshot.month.plusMonths(offset.toLong())
        if (month.year in 1900..9999) change { snapshot(month, activeCurrency) }
    }

    fun addAccount(
        name: String, opening: Long, date: LocalDate,
        bankId: String?, kind: AccountKind, currency: MoneyCurrency, saved: () -> Unit,
    ) = change(saved) { update(YearMonth.from(date), currency) { addAccount(name, opening, date, bankId, kind, currency) } }

    fun addOperation(operation: Operation, saved: () -> Unit) =
        change(saved) { update(YearMonth.from(operation.date), activeCurrency) { addOperation(operation) } }

    fun reviseOperation(original: Operation, replacement: Operation?, saved: () -> Unit) {
        val month = YearMonth.from(replacement?.date ?: original.date)
        change(saved) { update(month, activeCurrency) { reviseOperation(original, replacement) } }
    }

    fun addCategory(name: String, kind: OperationKind, parentId: String?, saved: () -> Unit) {
        val current = mutableState.value as? Workspace.Book ?: return
        change(saved) { update(current.snapshot.month, activeCurrency) { addCategory(name, kind, parentId) } }
    }

    fun addBank(name: String, saved: () -> Unit) {
        val current = mutableState.value as? Workspace.Book ?: return
        change(saved) { update(current.snapshot.month, activeCurrency) { addBank(name) } }
    }

    fun changePassword(credential: CharArray, next: CharArray, saved: () -> Unit) {
        val current = mutableState.value as? Workspace.Book
        if (current == null || current.busy || current.recoveryCode != null || session == null) {
            credential.fill(' '); next.fill(' '); return
        }
        change({
            saved()
            val updated = mutableState.value as? Workspace.Book
            if (updated != null) mutableState.value = updated.copy(message = "Парольная фраза изменена")
        }) {
            try {
                val recovery = Regex("CA1-[A-Za-z0-9_-]{43}").matches(credential.concatToString().trim())
                repository(current.number).changePassword(identity.id, credential, if (recovery) CredentialKind.Recovery else CredentialKind.Password, next)
                snapshot(current.snapshot.month, activeCurrency)
            } finally { credential.fill(' '); next.fill(' ') }
        }
    }

    fun saveCalendarMatch(plan: ru.crown.finance.ledger.PlanningEvent, key: ru.crown.finance.ledger.CalendarPaymentKey, expected: ru.crown.finance.ledger.CalendarMatchEvent?, operation: Operation?, saved: () -> Unit) {
        val current = mutableState.value as? Workspace.Book ?: return
        change(saved) { update(current.snapshot.month, activeCurrency) { saveCalendarMatch(plan, key, expected, operation) } }
    }

    fun saveCatalog(expected: ru.crown.finance.ledger.CatalogVersion, value: ru.crown.finance.ledger.CatalogValue, saved: () -> Unit) {
        val current = mutableState.value as? Workspace.Book ?: return
        change(saved) { update(current.snapshot.month, activeCurrency) { saveCatalog(expected, value) } }
    }

    fun saveInvestment(id: String, value: InvestmentPosition, expected: InvestmentVersion?, archived: Boolean, saved: () -> Unit) {
        val current = mutableState.value as? Workspace.Book ?: return
        change(saved) { update(current.snapshot.month, activeCurrency) { saveInvestment(id, value, expected, archived) } }
    }

    fun savePlan(id: String, name: String, value: ru.crown.finance.ledger.PlanningConditions, expected: ru.crown.finance.ledger.PlanningEvent?, archived: Boolean, saved: () -> Unit) {
        val current = mutableState.value as? Workspace.Book ?: return
        change(saved) { update(current.snapshot.month, activeCurrency) { savePlan(id, name, value, expected, archived) } }
    }

    fun saveDeposit(id: String, name: String, scenario: ru.crown.finance.ledger.DepositScenario, expected: ru.crown.finance.ledger.DepositEvent?, archived: Boolean, saved: () -> Unit) {
        val current = mutableState.value as? Workspace.Book ?: return
        change(saved) { update(current.snapshot.month, activeCurrency) { saveDeposit(id, name, scenario, expected, archived) } }
    }

    fun saveBonusProgram(name: String, expected: ru.crown.finance.ledger.BonusProgramEvent?, archived: Boolean, saved: () -> Unit) {
        val current = mutableState.value as? Workspace.Book ?: return
        change(saved) { update(current.snapshot.month, activeCurrency) { saveBonusProgram(name, expected, archived) } }
    }

    fun saveBonusEntry(entry: ru.crown.finance.ledger.BonusEntryEvent, expected: ru.crown.finance.ledger.BonusEntryEvent?, saved: () -> Unit) {
        val current = mutableState.value as? Workspace.Book ?: return
        change(saved) { update(current.snapshot.month, activeCurrency) { saveBonusEntry(entry, expected) } }
    }

    fun saveRule(rule: ru.crown.finance.ledger.CategoryRule, expected: ru.crown.finance.ledger.CategoryRuleEvent?, saved: () -> Unit) {
        val current = mutableState.value as? Workspace.Book ?: return
        change(saved) { update(current.snapshot.month, activeCurrency) { saveRule(rule, expected) } }
    }

    fun saveTag(name: String, expected: ru.crown.finance.ledger.TagEvent?, archived: Boolean, saved: () -> Unit) {
        val current = mutableState.value as? Workspace.Book ?: return
        change(saved) { update(current.snapshot.month, activeCurrency) { saveTag(name, expected, archived) } }
    }

    fun assignTags(id: String, expected: Set<String>, selected: Set<String>, saved: () -> Unit) {
        val current = mutableState.value as? Workspace.Book ?: return
        change(saved) { update(current.snapshot.month, activeCurrency) { assignTags(id, expected, selected) } }
    }

    fun saveFilter(name: String, query: ru.crown.finance.ledger.JournalQuery, expected: ru.crown.finance.ledger.FilterEvent?, archived: Boolean, saved: () -> Unit) {
        val current = mutableState.value as? Workspace.Book ?: return
        change(saved) { update(current.snapshot.month, activeCurrency) { saveFilter(name, query, expected, archived) } }
    }

    fun setPeriodClosed(month: YearMonth, closed: Boolean, reason: String) =
        change { update(month, activeCurrency) { setPeriodClosed(month, closed, reason) } }

    fun reconcile(preview: ReconciliationPreview, actualMinor: Long, saved: () -> Unit) =
        change(saved) { update(YearMonth.from(preview.date), activeCurrency) { reconcile(preview, actualMinor) } }

    fun inspectTransfer() {
        val current = mutableState.value as? Workspace.Book ?: return
        val book = session ?: return
        if (current.busy || current.recoveryCode != null) return
        mutableState.value = current.copy(busy = true, error = null, transferPreflight = null)
        lockRequested = false
        viewModelScope.launch {
            try {
                val report = book.transferPreflight()
                mutableState.value = current.copy(transferPreflight = report)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = current.copy(error = "Не удалось прочитать состав книги.")
            } finally {
                if (lockRequested) closeBook(background = true)
            }
        }
    }

    private fun change(saved: () -> Unit = {}, action: suspend BookSession.() -> LedgerSnapshot) {
        val current = mutableState.value as? Workspace.Book ?: return
        val book = session ?: return
        if (current.busy || current.recoveryCode != null) return
        mutableState.value = current.copy(busy = true, error = null)
        lockRequested = false
        viewModelScope.launch {
            try {
                val snapshot = book.action()
                val updateAlerts = current.paymentAlerts && snapshot.currency == MoneyCurrency.RUB &&
                    current.snapshot.currency == MoneyCurrency.RUB && (
                    current.snapshot.planningEvents != snapshot.planningEvents ||
                    current.snapshot.calendarMatchEvents != snapshot.calendarMatchEvents ||
                    current.snapshot.history != snapshot.history
                )
                val updated = if (updateAlerts) withContext(Dispatchers.IO) {
                    runCatching { alerts.update(current.number, paymentReminderDays(snapshot, LocalDate.now())) }.isSuccess
                } else true
                mutableState.value = current.copy(snapshot = snapshot, error = null, transferPreflight = null)
                saved()
                if (!updated) fileManagerError("Книга сохранена. Не удалось обновить напоминания.")
            } catch (error: CancellationException) {
                throw error
            } catch (error: IllegalArgumentException) {
                mutableState.value = current.copy(error = error.message ?: "Проверьте заполненные поля")
            } catch (_: ArithmeticException) {
                mutableState.value = current.copy(error = "Сумма превышает допустимый диапазон")
            } catch (_: Exception) {
                mutableState.value = current.copy(error = "Не удалось выполнить действие. Повторите попытку.")
            } finally {
                if (lockRequested) closeBook(background = true)
            }
        }
    }

    override fun onCleared() {
        pendingFile?.bytes?.fill(0)
        pendingFile = null
        pendingStatement = null
        clearPendingImage()
        (mutableState.value as? Workspace.Book)?.image?.previewJpeg?.fill(0)
        try {
            session?.close()
        } finally {
            demo.close()
        }
    }
}

class MainActivity : ComponentActivity() {
    private val model by viewModels<CrownViewModel>()
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        model.completePaymentAlertPermission(it)
    }
    private val writeDocument = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        model.saveFile(result.data?.data.takeIf { result.resultCode == RESULT_OK })
    }
    private val readCopy = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) model.setRestoreFile(result.data?.data)
    }

    private val readImage = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        model.setImageFile(result.data?.data.takeIf { result.resultCode == RESULT_OK })
    }

    private val readStatement = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        model.setStatementFile(result.data?.data.takeIf { result.resultCode == RESULT_OK })
    }
    private val verifyCopy = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) model.setInspectFile(result.data?.data)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent {
            val workspace = model.state.collectAsStateWithLifecycle().value
            CrownTheme {
                if (workspace is Workspace.Access && !workspace.creating && !workspace.busy &&
                    workspace.restoreFile == null && workspace.inspectFile == null
                ) {
                    LaunchedEffect(Unit) { ru.crown.finance.pairing.watchCopyOffers(this@MainActivity) }
                }
                when (workspace) {
                    is Workspace.Access -> AccessScreen(
                        workspace, model::create, model::open, model::showDemo,
                        chooseBook = model::chooseBook, showCreate = model::showCreateBook,
                        chooseBackup = ::chooseCopy,
                        cancelRestore = { model.setRestoreFile(null) },
                        restore = model::restore,
                        cancelInspect = { model.setInspectFile(null) },
                        inspect = model::inspectBackup,
                        cancelImage = model::cancelImageRecognition,
                        pairComputer = ru.crown.finance.pairing.pairingAction(this@MainActivity, allowCopy = true),
                    )
                    is Workspace.Demo -> FinanceScreen(workspace.content, model::showDemo, "Учебная книга", { model.closeBook() })
                    is Workspace.Book -> {
                        val code = workspace.recoveryCode
                        if (code != null) {
                            RecoveryScreen(code, model::acknowledgeRecovery, workspace.newBook)
                        } else {
                            val pairComputer = ru.crown.finance.pairing.pairingAction(this@MainActivity)
                            val commands = BookCommands(
                                    workspace.busy, workspace.error, model::clearError, model::changeMonth,
                                    model::addAccount, model::addOperation, model::reviseOperation,
                                    backup = { password -> model.prepareBackup(password, ::createFile) },
                                    export = { preview, format -> model.prepareExport(preview, format, ::createFile) },
                                    addCategory = model::addCategory,
                                    inspectBackup = { openCopy(verifyCopy) },
                                    setPeriodClosed = model::setPeriodClosed,
                                    reconcile = model::reconcile,
                                    chooseStatement = { openStatement() },
                                    importStatement = model::importStatement,
                                    addBank = model::addBank,
                                    saveTag = model::saveTag, assignTags = model::assignTags, saveFilter = model::saveFilter, saveRule = model::saveRule,
                                    saveBonusProgram = model::saveBonusProgram, saveBonusEntry = model::saveBonusEntry, changePassword = model::changePassword, saveDeposit = model::saveDeposit, savePlan = model::savePlan, saveCatalog = model::saveCatalog, saveCalendarMatch = model::saveCalendarMatch,
                                    paymentAlerts = workspace.paymentAlerts,
                                    setPaymentAlerts = ::requestPaymentAlerts,
                                    pairComputer = pairComputer,
                                    inspectTransfer = (model::inspectTransfer).takeIf { pairComputer != null },
                                    transferPreflight = workspace.transferPreflight,
                                    pairingBookId = workspace.pairingBookId.takeIf { pairComputer != null },
                                    copyForWindows = if (pairComputer == null) null else model::copyForWindows,
                                    syncActions = if (pairComputer == null) null else BookSyncActions(
                                        model::prepareSync, model::receiveSync, model::retrySync, model::inspectPendingSync, model::chooseSync,
                                    ),
                                    selectCurrency = model::selectCurrency,
                                    chooseImage = (::openImage).takeIf { imageRecognitionAvailable() && workspace.snapshot.currency == MoneyCurrency.RUB },
                                    saveInvestment = model::saveInvestment,
                                )
                            if (workspace.image != null) {
                                ru.crown.finance.ui.ImageReviewScreen(workspace.image, workspace.error, model::reviewImage, model::dismissImage)
                            } else if (workspace.statement != null) {
                                ru.crown.finance.ui.StatementReview(
                                    workspace.statement, workspace.snapshot, commands, model::dismissStatement,
                                )
                            } else {
                                key(workspace.number, workspace.snapshot.currency) {
                                    FinanceScreen(
                                        DemoState.Ready(workspace.snapshot), {}, workspace.name, { model.closeBook() },
                                        commands, notice = workspace.message,
                                        newBook = workspace.newBook, finishSetup = model::finishSetup,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun requestPaymentAlerts(enabled: Boolean) {
        val needsPermission = Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        model.requestPaymentAlerts(enabled, needsPermission) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun createFile(output: OutputFile): Boolean {
        val intent = localDocument(Intent.ACTION_CREATE_DOCUMENT)
            .setType(output.mime)
            .putExtra(Intent.EXTRA_TITLE, output.fileName)
        return try {
            writeDocument.launch(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun openImage(mode: ImageMode) {
        if (!model.beginImagePicker(mode)) return
        try {
            readImage.launch(localDocument(Intent.ACTION_OPEN_DOCUMENT).setType("image/*"))
        } catch (_: ActivityNotFoundException) {
            model.setImageFile(null)
            model.fileManagerError("Не удалось открыть файловый менеджер")
        } catch (_: SecurityException) {
            model.setImageFile(null)
            model.fileManagerError("Не удалось открыть файловый менеджер")
        }
    }

    private fun openStatement() {
        if (!model.beginStatementPicker()) return
        try {
            readStatement.launch(localDocument(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"))
        } catch (_: ActivityNotFoundException) {
            model.setStatementFile(null)
            model.fileManagerError("Не удалось открыть файловый менеджер")
        } catch (_: SecurityException) {
            model.setStatementFile(null)
            model.fileManagerError("Не удалось открыть файловый менеджер")
        }
    }

    private fun chooseCopy() = openCopy(readCopy)

    private fun openCopy(launcher: ActivityResultLauncher<Intent>) {
        val error = "Не удалось открыть файловый менеджер"
        try {
            launcher.launch(localDocument(Intent.ACTION_OPEN_DOCUMENT))
        } catch (_: ActivityNotFoundException) {
            model.fileManagerError(error)
        } catch (_: SecurityException) {
            model.fileManagerError(error)
        }
    }

    private fun localDocument(action: String) = Intent(action)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("application/octet-stream")
        .putExtra(Intent.EXTRA_LOCAL_ONLY, true)

    override fun onResume() {
        super.onResume()
        model.refreshBookLocations()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) model.closeBook(background = true)
    }
}
