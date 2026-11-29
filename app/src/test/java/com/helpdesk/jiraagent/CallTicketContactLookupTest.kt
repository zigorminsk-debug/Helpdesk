package com.helpdesk.jiraagent

import com.helpdesk.jiraagent.domain.CallTicketContactLookup
import com.helpdesk.jiraagent.model.ClientDirectoryEntry
import com.helpdesk.jiraagent.model.PhoneRegion
import org.junit.Assert.*
import org.junit.Test

class CallTicketContactLookupTest {
    @Test fun returnsAllExactCandidatesWithoutGuessingBySuffix() {
        val directory = listOf(
            ClientDirectoryEntry("Клиент А", "+375291234567"),
            ClientDirectoryEntry("Клиент Б", "8 (029) 123-45-67"),
            ClientDirectoryEntry("Другой", "+375331234567")
        )
        val found = CallTicketContactLookup.candidates("+375291234567", PhoneRegion.AUTO_BY_RU, "+375", emptyList(), directory)
        assertEquals(listOf("Клиент А", "Клиент Б"), found)
        assertTrue(CallTicketContactLookup.candidates("1234567", PhoneRegion.AUTO_BY_RU, "+375", emptyList(), directory).isEmpty())
    }

    @Test fun rejectsInvalidNumbers() {
        assertNull(CallTicketContactLookup.normalized("нет номера", PhoneRegion.AUTO_BY_RU, "+375"))
    }
}
