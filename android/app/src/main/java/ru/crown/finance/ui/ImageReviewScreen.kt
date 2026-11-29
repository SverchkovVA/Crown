package ru.crown.finance.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import ru.crown.finance.ledger.ImageRead
import ru.crown.finance.ledger.ImageRow
import ru.crown.finance.ledger.ReviewedImageRow
import ru.crown.finance.ledger.parseMinor

private enum class Movement(val multiplier: Int, val title: String) {
    Out(-1, "Списание"), In(1, "Поступление"),
}

private data class ImageEditorFields(
    val amount: String,
    val date: String,
    val movement: Movement?,
    val description: String = "",
    val checked: Boolean = false,
) {
    fun read(row: ImageRow): ReviewedImageRow? {
        if (row.cropped || row.currency != "RUB") return null
        val amount = parseMinor(amount)?.takeIf { it > 0 } ?: return null
        val date = dateValue(date) ?: return null
        val multiplier = movement?.multiplier ?: return null
        return ReviewedImageRow(row.index, amount * multiplier, date, description)
    }
}

@Composable
internal fun ImageReviewScreen(
    image: ImageRead, error: String?, review: (List<ReviewedImageRow>) -> Unit, close: () -> Unit,
) {
    val preview = remember(image) { decodePreview(image.previewJpeg) }
    DisposableEffect(preview) { onDispose { preview?.recycle() } }
    var fields by remember(image) {
        mutableStateOf(image.rows.associate { row ->
            row.index to ImageEditorFields(
                row.minor?.let(::amountText).orEmpty(), row.date?.format(datePattern).orEmpty(),
                Movement.entries.firstOrNull { it.multiplier == row.sign },
            )
        })
    }
    var highlighted by remember(image) { mutableStateOf<ImageRow?>(null) }
    var enlarged by remember(image) { mutableStateOf(false) }
    val ready = image.rows.mapNotNull { row -> fields.getValue(row.index).read(row) }
    val accepted = ready.filter { fields.getValue(it.index).checked }
    val body = rememberLazyListState()
    val scope = rememberCoroutineScope()
    BackHandler(onBack = close)

    Scaffold(
        modifier = Modifier.safeDrawingPadding().imePadding(),
        topBar = {
            Column(Modifier.padding(horizontal = 20.dp)) {
                TextButton(close) { Text("← Назад") }
                WorkspaceTitle(image.mode.title)
            }
        },
        bottomBar = {
            Surface {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                    error?.let { FormError(it) }
                    Button({ review(accepted) }, Modifier.fillMaxWidth(), enabled = preview != null && accepted.isNotEmpty()) {
                        Text("Подготовить строки (${accepted.size})")
                    }
                }
            }
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            state = body,
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                if (preview == null) FormError("Предпросмотр недоступен. Выберите снимок снова.")
                else {
                    ImageSourcePreview(preview, image, highlighted, enlarged)
                    TextButton({ enlarged = !enlarged }) {
                        Text(if (enlarged) "Свернуть снимок" else "Увеличить снимок")
                    }
                }
                if (image.nonCash > 0) Text("Бонусных строк вне денежных операций: ${image.nonCash}")
                Text("Сверьте сумму, дату и направление со снимком, затем отметьте проверенные строки.")
                if (ready.isNotEmpty()) {
                    TextButton({
                        val valid = ready.map(ReviewedImageRow::index).toSet()
                        fields = fields.mapValues { (index, value) -> value.copy(checked = index in valid) }
                    }) { Text("Отметить все заполненные строки") }
                }
            }
            items(image.rows, key = ImageRow::index) { row ->
                val value = fields.getValue(row.index)
                ImageReviewRow(row, value, preview != null, {
                    highlighted = row
                    enlarged = true
                    scope.launch { body.scrollToItem(0) }
                }) { edited -> fields = fields + (row.index to edited) }
            }
        }
    }
}

private fun decodePreview(jpeg: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
    if (bounds.outWidth !in 1..1600 || bounds.outHeight !in 1..1600) return null
    return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
}

@Composable
private fun ImageSourcePreview(bitmap: Bitmap, image: ImageRead, row: ImageRow?, enlarged: Boolean) {
    Box(Modifier.fillMaxWidth().height(if (enlarged) 460.dp else 156.dp).clipToBounds()) {
        Image(bitmap.asImageBitmap(), "Исходный снимок", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        if (row != null) Canvas(Modifier.fillMaxSize()) {
            val scale = minOf(size.width / image.width, size.height / image.height)
            val left = (size.width - image.width * scale) / 2
            val top = (size.height - image.height * scale) / 2
            val bounds = row.bounds
            drawRect(
                color = Color(0xFFFF7425),
                topLeft = Offset(left + bounds[0] * scale, top + bounds[1] * scale),
                size = Size((bounds[2] - bounds[0]) * scale, (bounds[3] - bounds[1]) * scale),
                style = Stroke(width = 2.dp.toPx()),
            )
        }
    }
}

@Composable
private fun ImageReviewRow(
    row: ImageRow, value: ImageEditorFields, sourceAvailable: Boolean,
    showSource: () -> Unit, change: (ImageEditorFields) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider()
        Text("Строка ${row.index}", style = MaterialTheme.typography.titleMedium)
        TextButton(showSource, enabled = sourceAvailable) { Text("Показать источник строки ${row.index}") }
        if (row.cropped) {
            FormError("Строка суммы у края изображения. Нужен полный снимок.")
        } else if (row.currency != "RUB") {
            FormError("В этой сборке подготовка из снимка доступна для RUB. Найдена валюта ${row.currency}.")
        } else {
            if (row.guessedCurrency) Text("Валюта по умолчанию · RUB")
            if (row.guessedYear) Text("Год подставлен из текущей даты")
            if (row.ambiguous) Text("Уточните сумму и направление по снимку")
            Entry(value.amount, { change(value.copy(amount = it.take(24), checked = false)) }, "Сумма без знака, ₽", false, KeyboardType.Decimal)
            Choice("Движение денег", value.movement, Movement.entries, Movement::title, true) {
                change(value.copy(movement = it, checked = false))
            }
            DateEntry(value.date, { change(value.copy(date = it, checked = false)) }, "Дата · ДД.ММ.ГГГГ", false)
            Entry(value.description, { change(value.copy(description = it.take(200), checked = false)) }, "Описание", false)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(value.checked, { change(value.copy(checked = it)) },
                    modifier = Modifier.semantics { contentDescription = "Проверена строка ${row.index}" },
                    enabled = sourceAvailable && value.read(row) != null)
                Text("Поля сверены со снимком")
            }
        }
    }
}
