package com.example.aiassistant.ui.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.aiassistant.core.memory.CoreFact
import com.example.aiassistant.core.memory.MemoryManager
import com.example.aiassistant.ui.AssistantViewModel
import com.example.aiassistant.ui.SectionCard
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Memory Inspector: view, edit or delete everything the AI has learned about you. */
@Composable
fun MemoryScreen(vm: AssistantViewModel) {
    val facts by vm.facts.collectAsState()
    val episodes by vm.episodes.collectAsState()
    var editing by remember { mutableStateOf<CoreFact?>(null) }
    var statement by remember { mutableStateOf("") }
    val fmt = remember { SimpleDateFormat("EEE d MMM, h:mm a", Locale.getDefault()) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionCard(
                "Teach the assistant",
                "Tell it a preference, e.g. \"Always reply formally to my manager\". It is stored as a fact you can edit below."
            ) {
                OutlinedTextField(
                    value = statement,
                    onValueChange = { statement = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    label = { Text("Preference") }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { vm.teach(statement.trim()); statement = "" },
                        enabled = statement.isNotBlank()
                    ) { Text("Remember this") }
                    OutlinedButton(onClick = { vm.consolidateNow() }) { Text("Consolidate now") }
                }
            }
        }

        item {
            Text(
                "Learned facts (${facts.size}/${MemoryManager.MAX_FACTS})",
                style = MaterialTheme.typography.titleMedium
            )
        }
        if (facts.isEmpty()) {
            item {
                Text(
                    "Nothing yet. Facts appear when you edit AI drafts or teach it preferences, and when nightly consolidation runs (charging + idle).",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        items(facts, key = { it.id }) { fact ->
            Card(Modifier.fillMaxWidth()) {
                androidx.compose.foundation.layout.Column(
                    Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text("${fact.category} · ${fact.entity}", style = MaterialTheme.typography.labelLarge)
                    Text(fact.rule)
                    Text(
                        "confidence ${"%.2f".format(fact.confidence)} · seen ${fact.reinforcement}× · updated ${fmt.format(Date(fact.updatedAt))}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row {
                        TextButton(onClick = { editing = fact }) { Text("Edit") }
                        TextButton(onClick = { vm.deleteFact(fact.id) }) { Text("Delete") }
                    }
                }
            }
        }

        item {
            Text("Recent activity (7-day window)", style = MaterialTheme.typography.titleMedium)
        }
        if (episodes.isEmpty()) {
            item { Text("No activity logged.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        items(episodes, key = { "e${it.id}" }) { e ->
            Text(
                "• ${fmt.format(Date(e.timestamp))}: ${e.summary}",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }

    editing?.let { fact ->
        var text by remember(fact.id) { mutableStateOf(fact.rule) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Edit fact") },
            text = {
                OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth())
            },
            confirmButton = {
                TextButton(onClick = { vm.editFact(fact.id, text); editing = null }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } }
        )
    }
}
