package ru.documentvault.core

import ru.documentvault.sync.UploadBatch
import ru.documentvault.sync.DocumentOrder
import ru.documentvault.sync.DocumentFilter
import ru.documentvault.sync.IdleLock
import kotlin.test.*

class DocumentPolicyTest {
    @Test fun partialBatch() {
        val seen = mutableListOf<Int>()
        val report = UploadBatch.run(listOf(1, 2, 3), { index ->
            seen.add(index)
            if (index == 2) throw java.io.IOException()
            if (index == 3) UploadBatch.Result.NO_OCR else UploadBatch.Result.COMPLETE
        }, {})
        assertEquals(listOf(1, 2, 3), seen)
        assertTrue(report.contains("2 из 3"))
        assertTrue(report.contains("Без распознавания: 1"))
    }
    @Test fun documentFilters() {
        val today = java.time.LocalDate.of(2028, 2, 1)
        assertTrue(DocumentFilter.FAVORITES.matches(null, null, today, true))
        assertFalse(DocumentFilter.FAVORITES.matches(null, null, today, false))
        fun accepts(days: Long) = DocumentFilter.SOON.matches(today.plusDays(days).toString(), null, today)
        assertFalse(accepts(-1))
        assertTrue(accepts(0))
        assertTrue(accepts(30))
        assertFalse(accepts(31))
        assertTrue(DocumentFilter.EXPIRED.matches("2028-01-31", null, today))
        assertFalse(DocumentFilter.EXPIRED.matches(today.toString(), null, today))
        assertTrue(DocumentFilter.NO_DATE.matches("invalid", null, today))
        assertTrue(DocumentFilter.NO_DATE.matches(null, null, today))
        assertTrue(DocumentFilter.NO_TEXT.matches(null, "  ", today))
        assertFalse(DocumentFilter.NO_TEXT.matches(null, "Договор", today))
    }

    @Test fun idleDeadline() {
        val idle = IdleLock()
        idle.touch(0)
        assertFalse(idle.expired(299999))
        idle.touch(150000)
        assertFalse(idle.expired(449999))
        assertTrue(idle.expired(450000))
    }
    @Test fun orderFiles() {
        val names = listOf("Банк", "Акт", "Паспорт")
        val dates = mapOf("Паспорт" to "2028-09-11", "Акт" to "2029-01-01")
        fun sorted(order: DocumentOrder) = names.sortedWith(order.comparator<String>({ it }, { dates[it] }))
        assertEquals(names, sorted(DocumentOrder.NEWEST))
        assertEquals(listOf("Акт", "Банк", "Паспорт"), sorted(DocumentOrder.NAME))
        assertEquals(listOf("Паспорт", "Акт", "Банк"), sorted(DocumentOrder.EXPIRY))
    }
}
