package com.helpdesk.jiraagent.domain

import com.helpdesk.jiraagent.model.RepairEquipmentItem
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

object RepairHistory {
    private val format = DateTimeFormatter.ofPattern("dd.MM.uuuu", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)
    fun parseDate(value: String): LocalDate? = runCatching { LocalDate.parse(value.trim(), format) }.getOrNull()
    fun validDate(value: String): Boolean = value.isBlank() || parseDate(value) != null
    fun warrantyLabel(value: String?, today: LocalDate = LocalDate.now()): String? {
        val date = value?.let(::parseDate) ?: return null
        val days = ChronoUnit.DAYS.between(today, date)
        return when {
            days < 0 -> "Гарантия закончилась $value"
            days == 0L -> "Гарантия заканчивается сегодня ($value)"
            days <= 30 -> "Гарантия до $value · осталось $days дн."
            else -> "Гарантия до $value"
        }
    }
    fun bySerial(items: List<RepairEquipmentItem>, serial: String, excludedId: String): List<RepairEquipmentItem> {
        val key = serial.trim()
        if (key.isEmpty()) return emptyList()
        return items.filter { !it.isDeleted && it.id != excludedId && it.serialNumber.trim().equals(key, ignoreCase = true) }
            .sortedByDescending { it.createdAtEpochMs }
    }
}
