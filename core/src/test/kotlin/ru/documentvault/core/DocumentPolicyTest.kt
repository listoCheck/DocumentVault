package ru.documentvault.core

import ru.documentvault.sync.DocumentOrder
import ru.documentvault.sync.IdleLock
import kotlin.test.*

class DocumentPolicyTest {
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
