package ru.crown.finance.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import ru.crown.finance.R

internal val shortcuts = listOf(Section.Accounts, Section.Directory, Section.Reports, Section.Bonuses, Section.History, Section.Periods)
internal val defaultPins = shortcuts.take(3)
private const val PinKey = "navigation_v1"

internal fun parsePins(value: String?): List<Section> {
    if (value == null) return defaultPins
    if (value.isEmpty()) return emptyList()
    val names = value.split(",")
    if (names.size > 3 || names.distinct().size != names.size) return defaultPins
    return names.map { name -> shortcuts.firstOrNull { it.name == name } ?: return defaultPins }
}

@Composable
internal fun navigationPreferences() = LocalContext.current.let { context ->
    remember(context) { context.getSharedPreferences("navigation", Context.MODE_PRIVATE) }
}

internal fun android.content.SharedPreferences.pins() = parsePins(getString(PinKey, null))
internal fun android.content.SharedPreferences.savePins(value: List<Section>) {
    edit { putString(PinKey, value.joinToString(",") { it.name }) }
}

@Composable
internal fun GroupLabel(text: String) {
    Text(
        text, Modifier.padding(top = 12.dp, bottom = 4.dp).semantics { heading() },
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.titleSmall,
    )
}

@Composable
internal fun MenuRow(
    title: String, icon: Int? = null, hint: String? = null, enabled: Boolean = true, open: () -> Unit,
) {
    Surface(onClick = open, enabled = enabled, color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) Icon(painterResource(icon), null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (hint != null) {
                    Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
            Icon(painterResource(R.drawable.ic_chevron), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
internal fun SectionHeading(title: String, back: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_back), "Назад") }
        WorkspaceTitle(title)
    }
}

@Composable
internal fun PinPage(pins: List<Section>, save: (List<Section>) -> Unit, back: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        SectionHeading("Нижняя панель", back)
        Text(
            "Закрепите до трёх разделов между «Операциями» и «Настройками». Изменения сохраняются на этом устройстве.",
            Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.bodyMedium,
        )
        GroupLabel("Закреплено · " + pins.size + " из 3")
        if (pins.size == 3) Text("Снимите отметку, чтобы добавить другой раздел.", style = MaterialTheme.typography.bodySmall)
        for (page in pins + (shortcuts - pins.toSet())) {
            val position = pins.indexOf(page)
            val chosen = position >= 0
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = chosen, enabled = chosen || pins.size < 3,
                    onCheckedChange = { save(if (chosen) pins - page else pins + page) },
                    modifier = Modifier.semantics { contentDescription = "Закрепить " + page.title },
                )
                Text(page.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                if (chosen) {
                    for (shift in listOf(-1, 1)) {
                        val target = position + shift
                        val direction = if (shift < 0) "Выше" else "Ниже"
                        IconButton(
                            onClick = {
                                save(pins.toMutableList().apply { add(target, removeAt(position)) })
                            },
                            enabled = target in pins.indices,
                        ) {
                            Icon(painterResource(R.drawable.ic_chevron), direction + " · " + page.title, Modifier.rotate(90f * shift))
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        TextButton({ save(defaultPins) }) { Text("По умолчанию") }
    }
}

@Composable
internal fun DirectoryPage(
    categories: () -> Unit, rules: () -> Unit, bonuses: () -> Unit, tags: () -> Unit,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
        WorkspaceTitle("Категории")
        GroupLabel("Распределение операций")
        MenuRow("Список категорий", R.drawable.ic_categories, "Доходы, расходы и подкатегории", open = categories)
        MenuRow("Правила категорий", R.drawable.ic_rules, "Подсказки при импорте выписки", open = rules)
        MenuRow("Теги и фильтры", R.drawable.ic_operations, "Метки и сохранённые условия поиска", open = tags)
        GroupLabel("Программы лояльности")
        MenuRow("Бонусы", R.drawable.ic_bonus, "Начисления и списания баллов по категориям", open = bonuses)
    }
}

internal data class GuideStep(val page: Section, val title: String, val hint: String)
internal val guideSteps = listOf(
    GuideStep(Section.Accounts, "Счета", "Добавьте первый счёт и укажите, сколько на нём денег."),
    GuideStep(Section.Operations, "Операции", "После создания счёта добавьте расход или загрузите выписку."),
    GuideStep(Section.Directory, "Категории", "Выберите категории для операций. Здесь же находятся правила, теги и бонусы."),
    GuideStep(Section.Reports, "Отчёты", "Листайте месяцы стрелками и сравнивайте расходы по категориям."),
    GuideStep(Section.Protection, "Защита книги", "Создайте зашифрованную копию. Сохраните её отдельно от телефона."),
)

@Composable
internal fun TourHint(index: Int, move: (Int) -> Unit, close: () -> Unit) {
    val step = guideSteps[index]
    val last = index == guideSteps.lastIndex
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text("Шаг " + (index + 1) + " из " + guideSteps.size + " · " + step.title, style = MaterialTheme.typography.titleMedium)
            Text(step.hint, style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (!last) TextButton(close) { Text("Пропустить") }
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                if (index > 0) TextButton({ move(index - 1) }) { Text("Назад") }
                TextButton({ if (last) close() else move(index + 1) }) { Text(if (last) "Готово" else "Далее") }
            }
        }
    }
}
