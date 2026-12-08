"""Чтение таблицы выписки из текстового слоя PDF на этом устройстве."""

import csv
import hashlib
import re
from dataclasses import dataclass, replace
from io import BytesIO, StringIO

from pypdf import PdfReader
from pypdf.errors import PyPdfError

from personal_finance.domain.errors import ValidationError
from personal_finance.domain.imports import (
    MAX_IMPORT_BYTES,
    MAX_IMPORT_ROWS,
    ImportDocument,
    digest_json,
)
from personal_finance.infrastructure.importing.statements import (
    CsvMapping,
    _named_column,
    _selected_columns,
    parse_csv,
)

MAX_PDF_PAGES = 60
_DAY = re.compile(r"(\d{2}\.\d{2}\.\d{4}|\d{4}-\d{2}-\d{2})(?=\s|$)")
_CURRENCY = re.compile(r"(?:\s*)([A-Z]{3}|₽|руб\.?)$", re.IGNORECASE)


@dataclass(frozen=True, slots=True)
class _Columns:
    date: str
    amount: str | None
    expense: str | None
    income: str | None
    direction: str | None
    note: str | None
    identifier: str | None
    currency: str | None


def _columns(header: tuple[str, ...]) -> _Columns | None:
    if len(set(header)) != len(header):
        return None
    day, amount, note, identifier, currency = _selected_columns(header)
    expense = _named_column(header, "сумма списания", "списание", "расход", "debit", "withdrawal")
    income = _named_column(header, "сумма зачисления", "зачисление", "приход", "credit", "deposit")
    direction = _named_column(header, "вид операции", "тип операции", "направление", "type")
    if day is None or (amount is None and not (expense and income)):
        return None
    return _Columns(day, amount, expense, income, direction, note, identifier, currency)


def _cells(text: str) -> tuple[str, ...]:
    return tuple(value.strip() for value in re.split(r" {2,}|\t+", text.strip()))


def _starts(text: str) -> tuple[int, ...]:
    return tuple(part.start() for part in re.finditer(r"\S(?:.*?\S)?(?= {2,}|\t|$)", text))


def _align_sparse_row(
    cells: tuple[str, ...], starts: tuple[int, ...], schema_starts: tuple[int, ...]
) -> tuple[str, ...]:
    if len(cells) != len(starts) or len(cells) > len(schema_starts):
        return cells
    aligned = [""] * len(schema_starts)
    for value, start in zip(cells, starts, strict=True):
        index = min(
            range(len(schema_starts)), key=lambda column: abs(schema_starts[column] - start)
        )
        if aligned[index]:
            return cells
        aligned[index] = value
    return tuple(aligned)


def _normalized_row(values: dict[str, str], columns: _Columns) -> tuple[str, ...]:
    raw_day = values[columns.date].split(maxsplit=1)[0] if values[columns.date] else ""
    if re.fullmatch(r"\d{2}\.\d{2}\.\d{4}", raw_day):
        day, month, year = raw_day.split(".")
        raw_day = f"{year}-{month}-{day}"
    raw_currency = values.get(columns.currency or "", "")
    if columns.amount:
        amount = values[columns.amount]
        direction = values.get(columns.direction or "", "").casefold()
        prefix = {
            "расход": "-",
            "списание": "-",
            "debit": "-",
            "expense": "-",
            "доход": "+",
            "зачисление": "+",
            "поступление": "+",
            "credit": "+",
            "income": "+",
        }.get(direction, "")
    else:
        debit = values.get(columns.expense or "", "")
        credit = values.get(columns.income or "", "")
        found = [("-", debit), ("+", credit)]
        nonempty = [(sign, value) for sign, value in found if value.strip() not in ("", "—", "-")]
        prefix, amount = nonempty[0] if len(nonempty) == 1 else ("", "")
    currency_suffix = _CURRENCY.search(amount)
    if currency_suffix and currency_suffix.start() > 0:
        suffix = currency_suffix[1]
        if not raw_currency:
            raw_currency = suffix
        if suffix.casefold() == raw_currency.casefold():
            amount = amount[: currency_suffix.start()].strip()
    if prefix and amount and amount[0] not in "+-−":
        amount = prefix + amount
    elif prefix and amount and amount[0].replace("−", "-") != prefix:
        amount = ""
    if amount and amount[0] not in "+-−":
        amount = ""
    return (
        raw_day,
        amount.replace(",", "."),
        values.get(columns.note or "", ""),
        values.get(columns.identifier or "", ""),
        raw_currency or "RUB",
    )


def parse_pdf(contents: bytes) -> ImportDocument:
    if not contents.startswith(b"%PDF-") or len(contents) > MAX_IMPORT_BYTES:
        raise ValidationError("Выберите непустую выписку PDF размером не более 8 МиБ.")
    rows: list[tuple[str, ...]] = []
    schema: tuple[str, ...] = ()
    columns = None
    schema_starts: tuple[int, ...] = ()
    blank_pages = 0
    try:
        reader = PdfReader(BytesIO(contents))
        if reader.is_encrypted:
            raise ValidationError("Сохраните выписку без пароля или скачайте её в CSV или OFX.")
        if len(reader.pages) > MAX_PDF_PAGES:
            raise ValidationError(f"PDF содержит более {MAX_PDF_PAGES} страниц. Разделите выписку.")
        for page in reader.pages:
            text = page.extract_text(extraction_mode="layout", layout_mode_space_vertically=False)
            if not text.strip():
                blank_pages += 1
                continue
            for line in text.splitlines():
                cells = _cells(line)
                new_columns = _columns(cells)
                if new_columns is not None:
                    if schema and cells != schema:
                        raise ValidationError(
                            "В PDF найдены таблицы с разными столбцами. Импортируйте их отдельно."
                        )
                    schema, columns = cells, new_columns
                    schema_starts = _starts(line)
                    continue
                if columns is None or not any(_DAY.match(cell) for cell in cells):
                    continue
                if (
                    len(cells) != len(schema)
                    and columns.amount is None
                    and len(schema_starts) == len(schema)
                ):
                    cells = _align_sparse_row(cells, _starts(line), schema_starts)
                rows.append(
                    _normalized_row(dict(zip(schema, cells, strict=True)), columns)
                    if len(cells) == len(schema)
                    else ("", "", "", "", "RUB")
                )
                if len(rows) > MAX_IMPORT_ROWS:
                    raise ValidationError("PDF содержит более 2000 строк. Разделите выписку.")
    except (PyPdfError, ValueError, RecursionError, NotImplementedError) as error:
        raise ValidationError(
            "Не удалось прочитать PDF. Скачайте выписку повторно или выберите CSV."
        ) from error
    if not rows:
        raise ValidationError(
            "В PDF не найдена таблица операций с текстовым слоем. "
            "Скачайте текстовую выписку или выберите CSV или OFX."
        )

    table = StringIO(newline="")
    writer = csv.writer(table, delimiter=";")
    writer.writerow(("Дата", "Сумма", "Описание", "ID", "Валюта"))
    writer.writerows(rows)
    document = parse_csv(
        table.getvalue().encode(),
        CsvMapping(
            "Дата",
            "Сумма",
            "Описание",
            "ID",
            "Валюта",
            date_format="%Y-%m-%d",
            decimal_separator=".",
        ),
    )
    warnings: tuple[str, ...] = (
        "Проверьте строки по PDF. Для сумм нужен знак или столбец направления.",
    )
    if blank_pages:
        warnings += (f"Страниц без текстового слоя: {blank_pages}. Сверьте полноту таблицы.",)
    return replace(
        document,
        file_hash=hashlib.sha256(contents).hexdigest(),
        scope_hash=digest_json("pdf-native-table-v1"),
        warnings=warnings,
    )
