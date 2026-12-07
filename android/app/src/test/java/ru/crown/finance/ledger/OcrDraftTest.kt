package ru.crown.finance.ledger

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class OcrDraftTest {
    private val date = LocalDate.of(2026, 11, 29)
    private val row = ImageRow(1, 250, -1, "RUB", date, false, false, false, false, listOf(20, 30, 100, 60))
    private val image = ImageRead(ImageMode.Card, "a".repeat(64), 1000, 800, byteArrayOf(), listOf(row), 0)
    private val correction = ReviewedImageRow(1, -225, date, "Учебная операция")

    @Test fun reviewKeepsImageRegionIdentityWhenAmountIsCorrected() {
        val first = image.toStatement(listOf(correction))
        val second = image.toStatement(listOf(correction.copy(signedMinor = -250)))
        val original = first.rows.single()
        val edited = second.rows.single()
        assertEquals(first.key("id", original), second.key("id", edited))
        assertNotEquals(original.payloadHash, edited.payloadHash)
        assertEquals(-225L, original.signedMinor)
    }

    @Test fun croppedForeignUnknownOrRepeatedRowsCannotBecomeFinancialDrafts() {
        for (bad in listOf(row.copy(cropped = true), row.copy(currency = "USD"))) {
            assertThrows(IllegalArgumentException::class.java) {
                image.copy(rows = listOf(bad)).toStatement(listOf(correction))
            }
        }
        assertThrows(IllegalArgumentException::class.java) { image.toStatement(listOf(correction.copy(index = 2))) }
        assertThrows(IllegalArgumentException::class.java) { image.toStatement(listOf(correction, correction)) }
    }
}
