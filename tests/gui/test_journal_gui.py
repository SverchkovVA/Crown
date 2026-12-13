from dataclasses import replace
from datetime import date
from uuid import uuid4

import pytest
from PySide6.QtCore import QDate, QPoint, Qt
from PySide6.QtWidgets import QDialog, QDialogButtonBox, QMessageBox

from personal_finance.domain.ledger import Operation, OperationDraft, OperationKind, OperationPart
from personal_finance.domain.models import AccountKind, CategoryKind, Money
from personal_finance.presentation.ledger_dialogs import (
    OperationDialog,
    OperationHistoryDialog,
    format_money,
)
from personal_finance.presentation.main_window import MainWindow
from personal_finance.presentation.tables import JOURNAL_HEADERS, JournalTable, replace_table


@pytest.fixture
def financial_data(session):
    account = session.catalog.add_account("Проверочные наличные", AccountKind.CASH)
    target = session.catalog.add_account("Проверочный банк", AccountKind.DEBIT)
    income = next(c for c in session.catalog.categories() if c.kind == CategoryKind.INCOME)
    expense = next(c for c in session.catalog.categories() if c.kind == CategoryKind.EXPENSE)
    return account, target, income, expense


@pytest.mark.parametrize(
    "kind,amount,expected",
    [
        (OperationKind.EXPENSE, "1 234,56", 123456),
        (OperationKind.INCOME, "1 234,56", 123456),
        (OperationKind.OPENING, "0,00", 0),
        (OperationKind.OPENING, "-12,34", -1234),
        (OperationKind.TRANSFER, "1 234,56", 123456),
    ],
)
def test_operation_dialog_builds_exact_financial_draft(
    qtbot,
    session,
    financial_data,
    kind,
    amount,
    expected,
):
    account, target, income, expense = financial_data
    dialog = OperationDialog(
        session.catalog.accounts(),
        session.catalog.categories(),
        session.catalog.institutions(),
        kind=kind,
        account_id=account.id,
    )
    qtbot.addWidget(dialog)
    dialog.show()
    dialog.occurred_on.setDate(QDate(2026, 10, 26))
    dialog.amount.setText(amount)
    if kind in (OperationKind.EXPENSE, OperationKind.INCOME):
        category = expense if kind == OperationKind.EXPENSE else income
        dialog.category.setCurrentIndex(dialog.category.findData(category.id))
    elif kind == OperationKind.TRANSFER:
        dialog.destination.setCurrentIndex(dialog.destination.findData(target.id))
        dialog.fee.setText("2,50")
        dialog.fee_category.setCurrentIndex(dialog.fee_category.findData(expense.id))
    dialog._validate()
    assert dialog.result() == QDialog.DialogCode.Accepted
    assert dialog.result_draft is not None
    assert dialog.result_draft.amount.minor == expected
    assert dialog.result_draft.kind == kind
    assert dialog.result_draft.occurred_on == date(2026, 10, 26)
    assert sum(post.amount.minor for post in dialog.result_draft.postings()) == 0
    if kind == OperationKind.TRANSFER:
        assert dialog.result_draft.fee.minor == 250


def test_operation_dialog_rejects_invalid_money_without_acceptance(
    qtbot,
    session,
    financial_data,
    monkeypatch,
):
    account, _, _, expense = financial_data
    errors = []
    monkeypatch.setattr(QMessageBox, "warning", lambda *args: errors.append(args[-1]))
    dialog = OperationDialog(
        session.catalog.accounts(),
        session.catalog.categories(),
        session.catalog.institutions(),
        account_id=account.id,
    )
    qtbot.addWidget(dialog)
    dialog.amount.setText("NaN")
    dialog.category.setCurrentIndex(dialog.category.findData(expense.id))
    dialog._validate()
    assert dialog.result() != QDialog.DialogCode.Accepted
    assert dialog.result_draft is None
    assert errors


def test_gui_add_edit_delete_history_and_clear_book(
    qtbot,
    session,
    financial_data,
    monkeypatch,
):
    account, _, _, expense = financial_data
    errors = []
    monkeypatch.setattr(QMessageBox, "warning", lambda *args: errors.append(args[-1]))
    window = MainWindow()
    qtbot.addWidget(window)
    window.activate_session(session)
    window.balance_date.setDate(QDate(2026, 10, 26))
    window.show()
    window.navigation.setCurrentRow(0)
    value = ["10,00"]

    def accept(dialog):
        assert dialog.kind.currentData() == OperationKind.EXPENSE.value
        dialog.account.setCurrentIndex(dialog.account.findData(account.id))
        dialog.category.setCurrentIndex(dialog.category.findData(expense.id))
        dialog.occurred_on.setDate(QDate(2026, 10, 26))
        dialog.amount.setText(value[0])
        dialog._validate()
        return dialog.result()

    monkeypatch.setattr(QDialog, "exec", lambda self: pytest.fail("Открыт отдельный диалог"))
    qtbot.mouseClick(window.add_operation_button, Qt.MouseButton.LeftButton)
    dialog = window._journal_forms.stack.currentWidget().widget()
    assert isinstance(dialog, OperationDialog) and not dialog.isWindow()
    accept(dialog)
    qtbot.waitUntil(lambda: not window._busy, timeout=15000)
    assert not errors
    assert window.operation_model.rowCount() == 1
    assert window.account_model.item(0, 4).text() == "-10,00"
    window.operation_table.selectRow(0)
    assert window.edit_operation_button.isEnabled()
    value[0] = "20,00"
    qtbot.mouseClick(window.edit_operation_button, Qt.MouseButton.LeftButton)
    dialog = window._journal_forms.stack.currentWidget().widget()
    assert isinstance(dialog, OperationDialog) and not dialog.isWindow()
    accept(dialog)
    qtbot.waitUntil(lambda: not window._busy, timeout=15000)
    assert window.account_model.item(0, 4).text() == "-20,00"
    window.operation_table.selectRow(0)
    qtbot.mouseClick(window.history_operation_button, Qt.MouseButton.LeftButton)
    history = window._journal_forms.stack.currentWidget().widget()
    assert isinstance(history, OperationHistoryDialog) and not history.isWindow()
    assert history.table.rowCount() == 2
    history.reject()
    qtbot.mouseClick(window.delete_operation_button, Qt.MouseButton.LeftButton)
    question = window._journal_forms.stack.currentWidget().widget()
    question.reject()
    assert window.operation_model.rowCount() == 1
    qtbot.mouseClick(window.delete_operation_button, Qt.MouseButton.LeftButton)
    question = window._journal_forms.stack.currentWidget().widget()
    assert not question.isWindow()
    question.findChild(QDialogButtonBox).button(QDialogButtonBox.StandardButton.Ok).click()
    qtbot.waitUntil(lambda: not window._busy, timeout=15000)
    assert window.operation_model.rowCount() == 0
    assert window.account_model.item(0, 4).text() == "0,00"
    window.show_deleted.setChecked(True)
    assert window.operation_model.rowCount() == 1
    assert window.operation_model.item(0, 7).text() == "Удалена"
    window.operation_table.selectRow(0)
    assert not window.edit_operation_button.isEnabled()
    assert not window.delete_operation_button.isEnabled()
    assert window.history_operation_button.isEnabled()
    qtbot.mouseClick(window.history_operation_button, Qt.MouseButton.LeftButton)
    history = window._journal_forms.stack.currentWidget().widget()
    assert history.table.rowCount() == 3
    history.reject()
    session.check_integrity()
    window.lock_book()
    assert window.session is None
    assert window.operation_model.rowCount() == 0
    assert window._journal_operations == []
    assert window._account_records == []
    assert not errors


@pytest.mark.parametrize("minor", [0, 1, -1, 123456789, -(2**63 - 1)])
def test_russian_money_format_round_trips_without_float(minor):
    money = Money(minor)
    assert Money.parse(format_money(money, include_currency=False)) == money


@pytest.mark.parametrize("kind", [OperationKind.EXPENSE, OperationKind.INCOME])
def test_split_dialog_exact_input_and_edit_prefill(qtbot, session, financial_data, kind):
    account, _, _, _ = financial_data
    category_kind = CategoryKind.INCOME if kind == OperationKind.INCOME else CategoryKind.EXPENSE
    categories = [c for c in session.catalog.categories() if c.kind == category_kind]
    dialog = OperationDialog(
        session.catalog.accounts(),
        session.catalog.categories(),
        session.catalog.institutions(),
        kind=kind,
        account_id=account.id,
    )
    qtbot.addWidget(dialog)
    dialog.show()
    dialog.amount.setText("1 000,00")
    qtbot.mouseClick(
        dialog.split, Qt.MouseButton.LeftButton, pos=QPoint(8, dialog.split.height() // 2)
    )
    assert dialog.split.isChecked()
    for index, value in enumerate(("700,00", "300,00")):
        dialog.parts._category(index).setCurrentIndex(
            dialog.parts._category(index).findData(categories[index].id)
        )
        dialog.parts._amount(index).setText(value)
    assert "сумма совпадает" in dialog.parts.summary.text()
    dialog._validate()
    assert dialog.result() == QDialog.DialogCode.Accepted
    draft = dialog.result_draft
    assert draft.category_id is None
    assert draft.parts == (
        OperationPart(categories[0].id, Money(70000)),
        OperationPart(categories[1].id, Money(30000)),
    )
    operation = session.ledger.add(draft)
    editing = OperationDialog(
        session.catalog.accounts(),
        session.catalog.categories(),
        session.catalog.institutions(),
        existing=operation,
    )
    qtbot.addWidget(editing)
    assert editing.split.isChecked()
    editing._validate()
    assert editing.result_draft == draft


def test_split_dialog_rejects_unallocated_remainder(qtbot, session, financial_data, monkeypatch):
    account, _, _, _ = financial_data
    categories = [c for c in session.catalog.categories() if c.kind == CategoryKind.EXPENSE]
    errors = []
    monkeypatch.setattr(QMessageBox, "warning", lambda *args: errors.append(args[-1]))
    dialog = OperationDialog(
        session.catalog.accounts(),
        session.catalog.categories(),
        session.catalog.institutions(),
        account_id=account.id,
    )
    qtbot.addWidget(dialog)
    dialog.amount.setText("100,00")
    dialog.split.setChecked(True)
    for index, value in enumerate(("70,00", "20,00")):
        dialog.parts._category(index).setCurrentIndex(
            dialog.parts._category(index).findData(categories[index].id)
        )
        dialog.parts._amount(index).setText(value)
    assert "осталось 10,00" in dialog.parts.summary.text()
    dialog._validate()
    assert dialog.result_draft is None and dialog.result() != QDialog.DialogCode.Accepted
    assert "точно совпадать" in errors[-1]


def test_legacy_dialog_keeps_single_category_and_hides_split(qtbot, session, financial_data):
    account, _, _, expense = financial_data
    dialog = OperationDialog(
        session.catalog.accounts(),
        session.catalog.categories(),
        session.catalog.institutions(),
        allow_splits=False,
        account_id=account.id,
    )
    qtbot.addWidget(dialog)
    dialog.show()
    assert not dialog.split.isVisible() and not dialog.parts.isVisible()
    dialog.amount.setText("10,00")
    dialog.category.setCurrentIndex(dialog.category.findData(expense.id))
    dialog._validate()
    assert dialog.result_draft.parts == ()


def test_history_details_show_accounts_fees_parts_and_selected_version(
    qtbot, session, financial_data
):
    account, target, _, expense = financial_data
    categories = [c for c in session.catalog.categories() if c.kind == CategoryKind.EXPENSE]
    first = Operation(
        str(uuid4()),
        str(uuid4()),
        OperationDraft(
            OperationKind.TRANSFER,
            date(2026, 10, 27),
            account.id,
            Money(10000),
            destination_account_id=target.id,
            fee=Money(100),
            fee_category_id=expense.id,
            note="Первая запись",
        ),
    )
    second = Operation(
        first.id, str(uuid4()), replace(first.draft, fee=Money(250), note="Исправление")
    )
    third = Operation(
        first.id,
        str(uuid4()),
        OperationDraft(
            OperationKind.EXPENSE,
            date(2026, 10, 27),
            account.id,
            Money(10000),
            parts=(
                OperationPart(categories[0].id, Money(7000)),
                OperationPart(categories[1].id, Money(3000)),
            ),
            note="Разделение",
        ),
    )
    dialog = OperationHistoryDialog(
        [first, second, third],
        accounts=session.catalog.accounts(),
        categories=session.catalog.categories(),
    )
    qtbot.addWidget(dialog)
    assert "Разделение по категориям:" in dialog.details.toPlainText()
    assert categories[1].name in dialog.details.toPlainText()
    assert "70,00 RUB" in dialog.details.toPlainText()
    dialog.table.setCurrentCell(0, 0)
    text = dialog.details.toPlainText()
    assert account.name in text and target.name in text
    assert "Комиссия: 1,00 RUB" in text and expense.name in text
    assert "Первая запись" in text and "Исправление" not in text
    dialog.table.setCurrentCell(1, 0)
    assert "Комиссия: 2,50 RUB" in dialog.details.toPlainText()
    assert "Исправление" in dialog.details.toPlainText()


def test_journal_guides_first_account_and_reveals_commission(qtbot, session, monkeypatch):
    window = MainWindow()
    qtbot.addWidget(window)
    window.activate_session(session)
    window.show()
    assert window.first_account_button.isVisible() and window.operation_table.isHidden()
    opened = []
    monkeypatch.setattr(window, "add_account", lambda *, panel: opened.append(panel))
    window.first_account_button.click()
    assert opened == [window._journal_forms]
    account = session.catalog.add_account("Первый", AccountKind.CASH)
    other = session.catalog.add_account("Второй", AccountKind.DEBIT)
    expense = next(c for c in session.catalog.categories() if c.kind == CategoryKind.EXPENSE)
    session.ledger.add(
        OperationDraft(OperationKind.EXPENSE, date(2026, 12, 1), account.id, Money(100), expense.id)
    )
    window.refresh()
    assert window.first_account_button.isHidden() and window.add_operation_button.isVisible()
    table = window.operation_table
    assert table.isVisible() and table.isColumnHidden(5) and table.isColumnHidden(8)
    assert window.operation_model.item(0, 4).textAlignment() & Qt.AlignmentFlag.AlignRight
    session.ledger.add(
        OperationDraft(
            OperationKind.TRANSFER,
            date(2026, 12, 2),
            account.id,
            Money(1000),
            destination_account_id=other.id,
            fee=Money(25),
            fee_category_id=expense.id,
        )
    )
    window.refresh()
    assert not table.isColumnHidden(5)
    table.selectAll()
    assert window.journal_count.text() == "Выбрано 2 из 2"
    assert window.journal_selection_tools.isHidden()


def test_wide_journal_shares_width_and_keeps_manual_column_size(qtbot):
    table = JournalTable()
    qtbot.addWidget(table)
    replace_table(table, JOURNAL_HEADERS, [[""] * len(JOURNAL_HEADERS)])
    table.configure_columns()
    table.setColumnHidden(5, True)
    table.setColumnHidden(8, True)
    table.resize(1500, 330)
    table.show()
    qtbot.waitUntil(lambda: table.columnWidth(6) > 200)
    assert table.horizontalHeader().length() == table.viewport().width()
    assert table.columnWidth(7) < table.columnWidth(3)
    table.setColumnWidth(2, 214)
    table.resize(630, 330)
    qtbot.waitUntil(lambda: table.columnWidth(2) == 214)
    assert table.horizontalScrollBar().maximum() > 0
