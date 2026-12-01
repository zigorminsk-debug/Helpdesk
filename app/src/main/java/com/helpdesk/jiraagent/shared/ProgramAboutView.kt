package com.helpdesk.jiraagent.shared

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.helpdesk.jiraagent.domain.ProgramReleaseHistory

/** Placed in the existing guide scroll container; it never opens a separate window. */
@Composable
fun ProgramAboutView(version: String, query: String) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val q = query.trim()
    val headingMatches = q.isNotEmpty() && ("О программе".contains(q, ignoreCase = true) || "история версий".contains(q, ignoreCase = true))
    val matches = remember(q, headingMatches) {
        if (q.isEmpty() || headingMatches) ProgramReleaseHistory.entries
        else ProgramReleaseHistory.entries.filter { it.version.contains(q, true) || it.status.contains(q, true) || it.changes.any { text -> text.contains(q, true) } }
    }
    if (q.isNotEmpty() && !headingMatches && matches.isEmpty()) return
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = { expanded = !expanded }) {
                Text("${if (expanded || q.isNotEmpty()) "▾" else "▸"} О программе · история версий", fontWeight = FontWeight.Bold)
            }
            if (expanded || q.isNotEmpty()) {
                Text("Help-CSL · установленная версия v${version.removePrefix("v")}", fontWeight = FontWeight.SemiBold)
                Text("История проекта по доступным тегам и описаниям релизов. Старые записи краткие и могут не содержать всех исправлений; последующие версии могли изменить прежнее поведение. Пропущенные номера не означают опубликованный релиз. Обновление истории входит в новые сборки.", style = MaterialTheme.typography.bodySmall)
                matches.forEach { item ->
                    HorizontalDivider()
                    Text("v${item.version} · ${item.status}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                    item.changes.forEach { text -> Text("• $text", style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}
