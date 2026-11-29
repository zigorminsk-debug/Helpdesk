package com.helpdesk.jiraagent.shared

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.helpdesk.jiraagent.domain.RepairHistory
import com.helpdesk.jiraagent.model.RepairEquipmentItem
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun RepairHistoryView(items: List<RepairEquipmentItem>, serial: String, excludedId: String) {
    val matches = remember(items, serial, excludedId) { RepairHistory.bySerial(items, serial, excludedId) }
    var expanded by remember(serial, excludedId) { mutableStateOf(false) }
    if (serial.isNotBlank()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { expanded = !expanded }) { Text("${if (expanded) "▾" else "▸"} История по номеру (${matches.size})") }
            if (expanded) {
                Text("Точное совпадение S/N или инвентарного номера в загруженном реестре. Совпадение не подтверждает владельца и полноту истории.", style = MaterialTheme.typography.bodySmall)
                if (matches.isEmpty()) Text("Другие записи не найдены.", style = MaterialTheme.typography.bodySmall)
                matches.take(30).forEach { item ->
                    val date = runCatching { Instant.ofEpochMilli(item.createdAtEpochMs).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("dd.MM.yyyy")) }.getOrDefault("—")
                    Text("${item.intakeNumber.ifBlank { "Ремонт" }} · $date · ${item.status.title}", fontWeight = FontWeight.SemiBold)
                    Text("${item.deviceModel} · ${item.clientName}\nНеисправность: ${item.reportedDefect.ifBlank { "—" }}\nРаботы: ${item.repairNotes.ifBlank { "—" }}", style = MaterialTheme.typography.bodySmall)
                    RepairHistory.warrantyLabel(item.warrantyUntil)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    HorizontalDivider()
                }
                if (matches.size > 30) Text("Показаны первые 30 записей.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
