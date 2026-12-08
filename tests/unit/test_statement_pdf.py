from datetime import date
from io import BytesIO

from pypdf import PdfWriter
from pypdf.generic import DecodedStreamObject, DictionaryObject, NameObject

from personal_finance.infrastructure.importing.pdf_statement import parse_pdf
from personal_finance.infrastructure.importing.statements import CsvMapping, parse_csv, propose_csv


def pdf_table(*rows):
    writer = PdfWriter()
    page = writer.add_blank_page(width=612, height=792)
    page[NameObject("/Resources")] = DictionaryObject(
        {
            NameObject("/Font"): DictionaryObject(
                {
                    NameObject("/F1"): DictionaryObject(
                        {
                            NameObject("/Type"): NameObject("/Font"),
                            NameObject("/Subtype"): NameObject("/Type1"),
                            NameObject("/BaseFont"): NameObject("/Helvetica"),
                        }
                    ),
                }
            ),
        }
    )
    operators = [
        f"BT /F1 10 Tf {x} {720 - line * 20} Td ({cell}) Tj ET"
        for line, row in enumerate(rows)
        for x, cell in zip((40, 170, 350, 480), row, strict=True)
        if cell
    ]
    stream = DecodedStreamObject()
    stream.set_data(chr(10).join(operators).encode("ascii"))
    page[NameObject("/Contents")] = writer._add_object(stream)
    result = BytesIO()
    writer.write(result)
    return result.getvalue()


def test_pdf_reads_signed_rows_and_leaves_unclear_direction_for_review():
    content = pdf_table(
        ("Date", "Description", "Amount", "Currency"),
        ("08.12.2026", "Test purchase", "-725.24", "RUB"),
        ("2026-12-09", "Test income", "+12000", "RUB"),
        ("2026-12-10", "Unclear direction", "100", "RUB"),
    )

    document = parse_pdf(content)

    assert [(row.occurred_on, row.amount.minor) for row in document.rows] == [
        (date(2026, 12, 8), -72524),
        (date(2026, 12, 9), 1200000),
    ]
    assert document.issues[0].position == 3
    assert parse_pdf(content).source_key(document.rows[0]) == document.source_key(document.rows[0])


def test_pdf_reads_separate_debit_and_credit_columns():
    content = pdf_table(
        ("Date", "Description", "Debit", "Credit"),
        ("08.12.2026", "Test purchase", "725.24", ""),
        ("09.12.2026", "Test income", "", "12000"),
    )

    document = parse_pdf(content)

    assert [row.amount.minor for row in document.rows] == [-72524, 1200000]
    assert not document.issues


def test_csv_auto_uses_card_amount_and_not_row_number_as_bank_id():
    contents = (
        (
            "№;Дата операции;Дата списания;Сумма в валюте операции;Валюта операции;"
            "Сумма в валюте карты;Валюта карты;Описание операции\n"
            "1;2026-12-08;2026-12-09;-8.00;EUR;−725.24;643;Учебная покупка\n"
        )
        .replace("−", "-")
        .encode("cp1251")
    )
    proposal = propose_csv(contents)
    assert (
        proposal.encoding,
        proposal.delimiter,
        proposal.date_format,
        proposal.decimal_separator,
    ) == ("cp1251", ";", "%Y-%m-%d", ".")
    day, amount, note, identifier, currency = proposal.selections
    assert (day, amount, note, identifier, currency) == (
        "Дата операции",
        "Сумма в валюте карты",
        "Описание операции",
        None,
        "Валюта карты",
    )
    assert day is not None and amount is not None
    document = parse_csv(
        contents,
        CsvMapping(
            day,
            amount,
            note,
            identifier,
            currency,
            proposal.delimiter,
            proposal.encoding,
            proposal.date_format,
            proposal.decimal_separator,
        ),
    )
    assert (document.rows[0].amount.minor, document.rows[0].occurred_on) == (
        -72524,
        date(2026, 12, 8),
    )
