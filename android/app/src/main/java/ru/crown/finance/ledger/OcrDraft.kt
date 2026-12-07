package ru.crown.finance.ledger

import java.time.LocalDate

internal enum class ImageMode(val title: String) { Card("Карточка операции"), History("История операций") }

internal data class ImageRow(
    val index: Int, val minor: Long?, val sign: Int, val currency: String, val date: LocalDate?,
    val guessedCurrency: Boolean, val guessedYear: Boolean, val cropped: Boolean, val ambiguous: Boolean,
    val bounds: List<Int>,
)

internal data class ImageRead(
    val mode: ImageMode,
    val sha256: String,
    val width: Int,
    val height: Int,
    val previewJpeg: ByteArray,
    val rows: List<ImageRow>,
    val nonCash: Int,
)

internal data class ReviewedImageRow(
    val index: Int, val signedMinor: Long, val date: LocalDate, val description: String,
)

internal fun ImageRead.toStatement(reviewed: List<ReviewedImageRow>): StatementDocument {
    require(sha256.matches(Regex("[0-9a-f]{64}")) && reviewed.isNotEmpty())
    require(reviewed.map(ReviewedImageRow::index).distinct().size == reviewed.size)
    val byIndex = rows.associateBy(ImageRow::index)
    val accepted = reviewed.map { row ->
        val source = requireNotNull(byIndex[row.index]) { "Строка отсутствует в выбранном снимке" }
        require(!source.cropped && source.currency == "RUB") { "Нужен полный снимок суммы в рублях" }
        val identity = digest(sha256 + ":" + source.bounds.joinToString(","))
        StatementRow(row.index, row.date, row.signedMinor, row.description.trim().ifBlank { "Операция из снимка" }, identity)
    }
    return StatementDocument("ocr", sha256, "image", accepted, emptyList())
}
