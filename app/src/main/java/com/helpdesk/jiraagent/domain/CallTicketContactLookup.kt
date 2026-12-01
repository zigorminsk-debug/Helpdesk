package com.helpdesk.jiraagent.domain

import com.helpdesk.jiraagent.model.ClientDirectoryEntry
import com.helpdesk.jiraagent.model.HelpdeskTicket
import com.helpdesk.jiraagent.model.PhoneRegion
import java.util.Locale

object CallTicketContactLookup {
    fun normalized(number: String, region: PhoneRegion, countryCode: String): String? =
        PhoneNumberNormalizer.normalizeSingle(number, region, countryCode, false)?.first

    fun candidates(number: String, region: PhoneRegion, countryCode: String,
                   tickets: List<HelpdeskTicket>, directory: List<ClientDirectoryEntry>): List<String> {
        val wanted = normalized(number, region, countryCode) ?: return emptyList()
        val fromDirectory = directory.filter { it.phone?.let { phone -> normalized(phone, region, countryCode) } == wanted }.map { it.name }
        val fromTickets = tickets.filter { ticket -> ticket.phoneNumbers.any { normalized(it.e164, region, countryCode) == wanted } }.map { it.reporterName }
        return (fromDirectory + fromTickets).map { it.trim() }.filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.ROOT) }.sortedBy { it.lowercase(Locale.ROOT) }.take(20)
    }
}
