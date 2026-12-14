"""Навигация по книге и локальные предпочтения устройства."""

import json
from collections.abc import Callable

from PySide6.QtCore import QSettings, Qt
from PySide6.QtWidgets import (
    QCheckBox,
    QFrame,
    QGridLayout,
    QHBoxLayout,
    QLabel,
    QListWidget,
    QListWidgetItem,
    QPushButton,
    QTabBar,
    QVBoxLayout,
    QWidget,
)

TITLES = (
    "Операции",
    "Бонусы",
    "Отчёты",
    "Счета",
    "Теги и фильтры",
    "Категории",
    "Периоды",
    "Правила категорий",
    "Настройки",
)
GROUP = (5, 7, 1, 4)
NAMES = ("Категории", "Правила", "Бонусы", "Теги и фильтры")
OPTIONAL = (1, 2, 3, 4, 5, 6, 7)
DEFAULTS = frozenset((2, 3, 5, 6))
KEY = "sidebar/v1"


def navigation_store() -> QSettings:
    return QSettings("Crown", "Navigation")


class Sections(QListWidget):
    """Идентификаторы страниц не зависят от позиции ярлыка в меню."""

    def __init__(self) -> None:
        super().__init__()
        self.setObjectName("sections")
        self.setAccessibleName("Разделы книги")
        self.addItems(TITLES)
        for i in range(len(TITLES)):
            self.item(i).setData(Qt.ItemDataRole.UserRole, i)

    def section(self, row: int) -> int:
        return int(self.item(row).data(Qt.ItemDataRole.UserRole))

    def go(self, section: int) -> None:
        for i in range(self.count()):
            if self.section(i) == section:
                self.setCurrentRow(i)
                return

    def mark_group(self, section: int) -> None:
        if section in GROUP and self.isRowHidden(self.currentRow()):
            for row in range(self.count()):
                if self.section(row) == 5 and not self.isRowHidden(row):
                    self.item(row).setSelected(True)
                    break

    def arrange(self, order: list[int], pinned: set[int]) -> None:
        active = self.section(self.currentRow()) if self.currentRow() >= 0 else 0
        self.blockSignals(True)
        try:
            items: dict[int, QListWidgetItem] = {}
            while self.count():
                key = self.section(0)
                items[key] = self.takeItem(0)
            for key in (0, *order, 8):
                item = items[key]
                self.addItem(item)
                item.setHidden(key in OPTIONAL and key not in pinned)
            self.go(active)
            self.mark_group(active)
        finally:
            self.blockSignals(False)


class SidebarPreferences(QWidget):
    def __init__(self, sections: Sections, storage: QSettings) -> None:
        super().__init__()
        self.sections = sections
        self.storage = storage
        self.order = list(OPTIONAL)
        self.pinned = set(DEFAULTS)
        try:
            state = json.loads(str(storage.value(KEY, "{}")))
            order, pinned = state["order"], state["pinned"]
            if (
                isinstance(order, list)
                and isinstance(pinned, list)
                and all(type(i) is int for i in order + pinned)
                and sorted(order) == list(OPTIONAL)
                and set(pinned) <= set(OPTIONAL)
            ):
                self.order, self.pinned = order, set(pinned)
        except (ValueError, KeyError, TypeError):
            pass
        outer = QVBoxLayout(self)
        outer.setContentsMargins(0, 0, 0, 0)
        head = QHBoxLayout()
        title = QLabel("Боковая панель")
        title.setObjectName("sectionTitle")
        head.addWidget(title, 1)
        self.reset = QPushButton("По умолчанию")
        self.reset.clicked.connect(self._reset)
        head.addWidget(self.reset)
        outer.addLayout(head)
        hint = QLabel("Выберите разделы и их порядок. Остальные доступны в меню «Все разделы».")
        hint.setWordWrap(True)
        hint.setObjectName("muted")
        outer.addWidget(hint)
        frame = QFrame()
        frame.setObjectName("card")
        self.grid = QGridLayout(frame)
        self.grid.setContentsMargins(14, 8, 14, 8)
        self.grid.setVerticalSpacing(2)
        self.grid.setColumnStretch(0, 1)
        self.controls: dict[int, tuple[QCheckBox, QPushButton, QPushButton]] = {}
        for key in OPTIONAL:
            check = QCheckBox(TITLES[key])
            check.toggled.connect(lambda value, k=key: self._toggle(k, value))
            up, down = QPushButton("↑"), QPushButton("↓")
            for arrow, caption, delta in ((up, "Выше", -1), (down, "Ниже", 1)):
                arrow.setObjectName("moveSection")
                arrow.setAccessibleName(caption + " · " + TITLES[key])
                arrow.setToolTip(arrow.accessibleName())
                arrow.clicked.connect(lambda checked=False, k=key, d=delta: self._move(k, d))
            self.controls[key] = (check, up, down)
        outer.addWidget(frame)
        self.feedback = QLabel("Настройки сохраняются только на этом компьютере.")
        self.feedback.setObjectName("muted")
        self.feedback.setWordWrap(True)
        outer.addWidget(self.feedback)
        self._layout()

    def _layout(self) -> None:
        previous: QWidget = self.reset
        for row, key in enumerate(self.order):
            check, up, down = self.controls[key]
            check.blockSignals(True)
            check.setChecked(key in self.pinned)
            check.blockSignals(False)
            up.setEnabled(row > 0)
            down.setEnabled(row < len(self.order) - 1)
            for column, widget in enumerate(self.controls[key]):
                self.grid.removeWidget(widget)
                self.grid.addWidget(widget, row, column)
                QWidget.setTabOrder(previous, widget)
                previous = widget

    def _reset(self) -> None:
        self.order = list(OPTIONAL)
        self.pinned = set(DEFAULTS)
        self._layout()
        self._save()

    def _toggle(self, key: int, value: bool) -> None:
        if value:
            self.pinned.add(key)
        else:
            self.pinned.discard(key)
        self._save()

    def _move(self, key: int, delta: int) -> None:
        i = self.order.index(key)
        j = i + delta
        if 0 <= j < len(self.order):
            self.order[i], self.order[j] = self.order[j], self.order[i]
            self._layout()
            self._save()

    def _save(self) -> None:
        self.sections.arrange(self.order, self.pinned)
        self.storage.setValue(KEY, json.dumps(dict(order=self.order, pinned=sorted(self.pinned))))
        self.storage.sync()
        self.feedback.setText(
            "Панель сохранена на этом компьютере."
            if self.storage.status() == QSettings.Status.NoError
            else "Не удалось сохранить панель. Изменения действуют до выхода."
        )


def related_tabs(section: int, go: Callable[[int], None]) -> QTabBar:
    bar = QTabBar()
    bar.setObjectName("related")
    bar.setAccessibleName("Категории, правила, бонусы и теги")
    bar.setDrawBase(False)
    bar.setExpanding(False)
    for name in NAMES:
        bar.addTab(name)
    bar.setCurrentIndex(GROUP.index(section))

    def switch(index: int) -> None:
        bar.blockSignals(True)
        bar.setCurrentIndex(GROUP.index(section))
        bar.blockSignals(False)
        go(GROUP[index])

    bar.currentChanged.connect(switch)
    return bar


class BookTour(QFrame):
    """Подсказки на настоящих страницах книги без создания учебных записей."""

    STEPS = (
        (
            3,
            "Счета и остатки",
            "Добавьте счёт. Выберите его и укажите начальный остаток на дату начала учёта.",
        ),
        (
            0,
            "Операции",
            "После создания счёта добавьте расход или доход. "
            "Для выписки выберите «Импорт и экспорт».",
        ),
        (
            5,
            "Категории и бонусы",
            "Категории объединяют траты, правила подсказывают категорию при импорте. "
            "Баллы учитываются отдельно.",
        ),
        (2, "Отчёты", "Здесь можно сравнить доходы и расходы, составить бюджет и перейти к целям."),
        (
            8,
            "Защита книги",
            "Создайте зашифрованную копию с отдельным паролем. "
            "Для обмена используйте кнопку «Телефон» в боковой панели.",
        ),
    )

    def __init__(self, go: Callable[[int], None]) -> None:
        super().__init__()
        self.setObjectName("guide")
        self.go = go
        self.step = 0
        self.origin = 0
        layout = QVBoxLayout(self)
        heading = QHBoxLayout()
        self.title = QLabel()
        self.title.setObjectName("sectionTitle")
        self.previous = QPushButton("Назад")
        self.skip = QPushButton("Пропустить")
        self.advance = QPushButton("Далее")
        self.advance.setObjectName("primary")
        self.advance.clicked.connect(self._next)
        self.previous.clicked.connect(lambda: self._show(self.step - 1))
        self.skip.clicked.connect(self.finish)
        heading.addWidget(self.title, 1)
        self.title.setWordWrap(True)
        for widget in (self.skip, self.previous, self.advance):
            heading.addWidget(widget)
        layout.addLayout(heading)
        self.text = QLabel()
        self.text.setWordWrap(True)
        layout.addWidget(self.text)
        self.hide()

    def start(self, origin: int) -> None:
        self.origin = origin
        self.show()
        self._show(0)

    def _show(self, index: int) -> None:
        self.step = index
        section, title, hint = self.STEPS[index]
        self.title.setText(f"{index + 1} из {len(self.STEPS)} · {title}")
        self.text.setText(hint)
        self.previous.setVisible(index > 0)
        self.skip.setVisible(index < len(self.STEPS) - 1)
        self.advance.setText("Готово" if index == len(self.STEPS) - 1 else "Далее")
        self.go(section)
        self.advance.setFocus()

    def _next(self) -> None:
        if self.step + 1 == len(self.STEPS):
            self.finish()
        else:
            self._show(self.step + 1)

    def finish(self) -> None:
        self.hide()
        self.go(self.origin)
