"""Стандартные команды буфера обмена для таблиц Qt."""

import csv
from io import StringIO

from PySide6.QtCore import QPersistentModelIndex, Qt
from PySide6.QtGui import QKeyEvent, QKeySequence
from PySide6.QtWidgets import QAbstractItemView, QApplication, QTableView


def table_key(table: QTableView, event: QKeyEvent) -> bool:
    if event.matches(QKeySequence.StandardKey.Copy):
        _copy_selection(table)
        return True
    if event.matches(QKeySequence.StandardKey.Paste):
        if table.editTriggers() == QAbstractItemView.EditTrigger.NoEditTriggers:
            return False
        return _paste_selection(table)
    return False


def _copy_selection(table: QTableView) -> None:
    items = {
        (index.row(), index.column()): index.data(Qt.ItemDataRole.DisplayRole)
        for index in table.selectedIndexes()
        if not table.isRowHidden(index.row()) and not table.isColumnHidden(index.column())
    }
    if not items:
        return
    rows = sorted({row for row, _ in items})
    columns = sorted({column for _, column in items}, key=table.horizontalHeader().visualIndex)
    output = StringIO(newline="")
    writer = csv.writer(output, delimiter="\t", lineterminator="\n")
    writer.writerows([items.get((row, column)) for column in columns] for row in rows)
    QApplication.clipboard().setText(output.getvalue().removesuffix("\n"))


def _paste_selection(table: QTableView) -> bool:
    model = table.model()
    start = table.currentIndex()
    if model is None or not start.isValid():
        return False
    content = QApplication.clipboard().text()
    if not content:
        return False
    try:
        values = list(csv.reader(StringIO(content, newline=""), delimiter="\t", strict=True))
    except csv.Error:
        return True
    targets: list[tuple[QPersistentModelIndex, str]] = []
    for row, fields in enumerate(values, start.row()):
        for column, value in enumerate(fields, start.column()):
            index = model.index(row, column)
            if not index.isValid() or not model.flags(index) & Qt.ItemFlag.ItemIsEditable:
                return True
            targets.append((QPersistentModelIndex(index), value))
    for target, value in targets:
        model.setData(
            model.index(target.row(), target.column(), target.parent()),
            value,
            Qt.ItemDataRole.EditRole,
        )
    return True
