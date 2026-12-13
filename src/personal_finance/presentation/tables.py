"""Цельное обновление таблицы без публикации частично заполненных строк."""

from collections.abc import Callable
from html import escape

from PySide6.QtCore import Qt
from PySide6.QtGui import QResizeEvent, QStandardItem, QStandardItemModel
from PySide6.QtWidgets import QHeaderView, QTableView

ACCOUNT_HEADERS = ["Название", "Тип", "Банк", "Валюта", "Остаток"]
JOURNAL_HEADERS = [
    "Дата",
    "Вид",
    "Счёт",
    "Назначение",
    "Сумма",
    "Комиссия",
    "Примечание",
    "Состояние",
    "Теги",
]


class JournalTable(QTableView):
    """Свободное место делят текстовые столбцы. Ширину можно изменить мышью."""

    def __init__(self) -> None:
        super().__init__()
        self._widths = {2: 127, 3: 131, 6: 151}
        self._fitting = False
        self.setHorizontalScrollMode(QTableView.ScrollMode.ScrollPerPixel)

    def configure_columns(self) -> None:
        header = self.horizontalHeader()
        header.setSectionResizeMode(QHeaderView.ResizeMode.ResizeToContents)
        for column, width in self._widths.items():
            header.setSectionResizeMode(column, QHeaderView.ResizeMode.Interactive)
            self.setColumnWidth(column, width)
        header.sectionResized.connect(self._remember_width)

    def _remember_width(self, column: int, old: int, width: int) -> None:
        if column in self._widths and not self._fitting:
            self._widths[column] = width

    def fit_columns(self) -> None:
        if self._fitting or not self.isVisible():
            return
        self._fitting = True
        try:
            header = self.horizontalHeader()
            header.resizeSections()
            fixed = sum(self.columnWidth(i) for i in range(header.count()) if i not in self._widths)
            extra = max(0, self.viewport().width() - fixed - sum(self._widths.values()))
            share, remainder = divmod(extra, len(self._widths))
            for position, (column, width) in enumerate(self._widths.items()):
                self.setColumnWidth(column, width + share + (position < remainder))
        finally:
            self._fitting = False

    def resizeEvent(self, event: QResizeEvent) -> None:
        super().resizeEvent(event)
        self.fit_columns()


def replace_table(
    view: QTableView,
    headers: list[str],
    rows: list[list[str]],
    *,
    right_columns: tuple[int, ...] = (),
    selection_changed: Callable[[], None] | None = None,
) -> QStandardItemModel:
    model = QStandardItemModel(len(rows), len(headers), view)
    model.setHorizontalHeaderLabels(headers)
    for column in right_columns:
        model.horizontalHeaderItem(column).setTextAlignment(
            Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter
        )
    number_font = view.font()
    number_font.setBold(True)
    for row, values in enumerate(rows):
        for column, value in enumerate(values):
            item = QStandardItem(value)
            item.setEditable(False)
            item.setToolTip("<p>" + escape(value).replace("\n", "<br>") + "</p>")
            if column in right_columns:
                item.setFont(number_font)
                item.setTextAlignment(Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter)
            model.setItem(row, column, item)
    old_model = view.model()
    old_selection = view.selectionModel()
    if old_selection is not None:
        old_selection.blockSignals(True)
    view.setModel(model)
    if selection_changed is not None:
        view.selectionModel().selectionChanged.connect(selection_changed)
    if old_selection is not None and old_selection.parent() is view:
        old_selection.deleteLater()
    if old_model is not None and old_model.parent() is view:
        old_model.deleteLater()
    return model
