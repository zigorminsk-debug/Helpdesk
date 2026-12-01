package com.helpdesk.jiraagent.shared

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.helpdesk.jiraagent.domain.CallTicketContactLookup
import com.helpdesk.jiraagent.model.AppSettings
import com.helpdesk.jiraagent.model.ClientDirectoryEntry
import com.helpdesk.jiraagent.model.HelpdeskTicket

@Composable
fun CallTicketPrefillView(tickets: List<HelpdeskTicket>, directory: List<ClientDirectoryEntry>, settings: AppSettings, onInsert: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var phone by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf("") }
    var inserted by remember { mutableStateOf(false) }
    val normalized = remember(phone, settings.phoneRegion, settings.customCountryCode) {
        CallTicketContactLookup.normalized(phone, settings.phoneRegion, settings.customCountryCode)
    }
    val matches = remember(phone, settings.phoneRegion, settings.customCountryCode, tickets, directory) {
        CallTicketContactLookup.candidates(phone, settings.phoneRegion, settings.customCountryCode, tickets, directory)
    }
    TextButton(onClick = { open = !open }) { Text(if (open) "▾ Заявка после звонка" else "▸ Заявка после звонка") }
    if (open) {
        Text("Введите номер вручную. Поиск использует только загруженных клиентов и заявки; журнал звонков не читается. Проверьте совпадение перед вставкой.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(value = phone, onValueChange = { phone = it.take(32); selected = ""; inserted = false }, label = { Text("Телефон звонящего") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (phone.isNotBlank() && normalized == null) Text("Введите полный телефонный номер с кодом.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        if (normalized != null) {
            Text(if (matches.isEmpty()) "Клиент в загруженных данных не найден. Номер можно вставить без имени." else "Возможные клиенты (выберите после проверки):", style = MaterialTheme.typography.bodySmall)
            matches.forEach { name ->
                TextButton(onClick = { selected = if (selected == name) "" else name }) { Text("${if (selected == name) "✓ " else ""}$name") }
            }
            OutlinedButton(enabled = !inserted, onClick = {
                onInsert("Телефон: $normalized" + if (selected.isBlank()) "" else "\nКлиент: $selected")
                inserted = true
            }) { Text(if (inserted) "Вставлено в описание" else "Вставить в описание") }
        }
    }
}
