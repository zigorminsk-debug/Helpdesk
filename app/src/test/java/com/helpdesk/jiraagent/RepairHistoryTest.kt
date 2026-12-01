package com.helpdesk.jiraagent

import com.helpdesk.jiraagent.domain.RepairHistory
import com.helpdesk.jiraagent.model.RepairEquipmentCodec
import com.helpdesk.jiraagent.model.RepairEquipmentItem
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class RepairHistoryTest {
    @Test fun validatesDatesAndDisplaysExpiry() {
        assertTrue(RepairHistory.validDate(""))
        assertTrue(RepairHistory.validDate("29.02.2028"))
        assertFalse(RepairHistory.validDate("29.02.2027"))
        assertFalse(RepairHistory.validDate("2028-02-29"))
        val today = LocalDate.of(2028, 2, 1)
        assertTrue(RepairHistory.warrantyLabel("29.02.2028", today)!!.contains("28 дн."))
        assertTrue(RepairHistory.warrantyLabel("01.02.2028", today)!!.contains("сегодня"))
        assertTrue(RepairHistory.warrantyLabel("31.01.2028", today)!!.contains("закончилась"))
        assertNull(RepairHistory.warrantyLabel(null, today))
    }

    @Test fun historyUsesExactSerialAndIgnoresDeletedAndCurrent() {
        val items = listOf(
            RepairEquipmentItem(id = "a", serialNumber = "SN-001", createdAtEpochMs = 1),
            RepairEquipmentItem(id = "b", serialNumber = " sn-001 ", createdAtEpochMs = 2),
            RepairEquipmentItem(id = "c", serialNumber = "SN-001", isDeleted = true),
            RepairEquipmentItem(id = "d", serialNumber = "SN-0012")
        )
        assertEquals(listOf("b"), RepairHistory.bySerial(items, "SN-001", "a").map { it.id })
        assertTrue(RepairHistory.bySerial(items, "", "").isEmpty())
    }

    @Test fun warrantyRoundTripsInSharedRegistryAndOldRecordsRemainReadable() {
        val item = RepairEquipmentItem(id = "a", warrantyUntil = "01.12.2028")
        assertEquals(item.warrantyUntil, RepairEquipmentCodec.decodeEntryComment(RepairEquipmentCodec.encodeEntryComment(item))!!.warrantyUntil)
        val legacy = """[HELPCSL_REPAIR_ENTRY_V1]\n{"id":"old","status":"RECEIVED"}"""
        assertNull(RepairEquipmentCodec.decodeEntryComment(legacy)!!.warrantyUntil)
    }
}
