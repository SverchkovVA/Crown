from PySide6.QtCore import QEvent, Qt
from PySide6.QtGui import QKeyEvent
from PySide6.QtWidgets import QAbstractItemView, QApplication, QTableWidget, QTableWidgetItem

from personal_finance.presentation.table_keys import table_key


def control(key):
    return QKeyEvent(QEvent.Type.KeyPress, key, Qt.KeyboardModifier.ControlModifier)


def test_copy_and_paste_two_columns_keep_read_only_table_unchanged(qtbot):
    table = QTableWidget(2, 2)
    qtbot.addWidget(table)
    table.setSelectionMode(QAbstractItemView.SelectionMode.ExtendedSelection)
    for row in range(2):
        for column in range(2):
            table.setItem(row, column, QTableWidgetItem(str(row * 2 + column)))
    table.setCurrentCell(0, 0)
    table.selectAll()
    assert table_key(table, control(Qt.Key.Key_C))
    assert QApplication.clipboard().text() == "0\t1\n2\t3"
    QApplication.clipboard().setText("а\tб\nв\tг")
    table.setEditTriggers(QAbstractItemView.EditTrigger.NoEditTriggers)
    assert not table_key(table, control(Qt.Key.Key_V))
    assert table.item(0, 0).text() == "0"
    table.setEditTriggers(QAbstractItemView.EditTrigger.DoubleClicked)
    assert table_key(table, control(Qt.Key.Key_V))
    assert [table.item(row, column).text() for row in range(2) for column in range(2)] == [
        "а",
        "б",
        "в",
        "г",
    ]
