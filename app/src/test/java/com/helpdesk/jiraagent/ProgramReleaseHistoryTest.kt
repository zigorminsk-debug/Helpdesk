package com.helpdesk.jiraagent

import com.helpdesk.jiraagent.domain.ProgramReleaseHistory
import org.junit.Assert.*
import org.junit.Test

class ProgramReleaseHistoryTest {
    @Test fun bundledHistoryIsReadableAndIncludesPublishedAndHistoricalVersions() {
        val entries = ProgramReleaseHistory.entries
        assertTrue(entries.size >= 68)
        assertEquals(entries.size, entries.map { it.version }.distinct().size)
        assertTrue(entries.any { it.version == "1.0.102" && it.changes.isNotEmpty() })
        assertTrue(entries.any { it.version == "1.0.1" && it.status.contains("тег") })
        assertTrue(entries.zipWithNext().all { (a, b) -> a.version.substringAfterLast('.').toInt() > b.version.substringAfterLast('.').toInt() })
    }
}
