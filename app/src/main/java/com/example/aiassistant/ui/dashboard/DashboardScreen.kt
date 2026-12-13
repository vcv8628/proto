package com.example.aiassistant.ui.dashboard

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.aiassistant.core.ResponderMode
import com.example.aiassistant.services.CachedMessage
import com.example.aiassistant.services.ReplyCache
import com.example.aiassistant.ui.AssistantViewModel
import com.example.aiassistant.ui.SectionCard
import kotlinx.coroutines.delay

@Composable
fun DashboardScreen(vm: AssistantViewModel) {
    val autoReply by vm.autoReply.collectAsState()
    val mode by vm.mode.collectAsState()
    val vips by vm.vips.collectAsState()
    val groups by vm.groups.collectAsState()
    val messages by vm.messages.collectAsState()
    val drafts by vm.drafts.collectAsState()
    val email by vm.email.collectAsState()

    // Messages live in the cache for 10 minutes only.
    LaunchedEffect(Unit) {
        while (true) {
            ReplyCache.purge()
            delay(30_000)
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        SectionCard(
            "Recent messages",
            "Replyable notifications from the last 10 minutes (groups and promos are filtered out locally)."
        ) {
            if (messages.isEmpty()) {
                Text("Nothing waiting.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            messages.forEachIndexed { i, msg ->
                if (i > 0) HorizontalDivider()
                MessageItem(msg, drafts[msg.key], vm)
            }
        }

        SectionCard(
            "Auto-reply",
            "Replies to new 1:1 messages automatically using what the assistant knows about you. 60 s cooldown per sender."
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Auto-reply to messages", Modifier.weight(1f))
                Switch(checked = autoReply, onCheckedChange = { vm.setAutoReply(it) })
            }
        }

        SectionCard(
            "Missed-call responder",
            "Sends one SMS (or replies in the caller's chat) after a missed call. Max one per caller every 2 hours."
        ) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ResponderMode.entries.forEach { m ->
                    FilterChip(selected = mode == m, onClick = { vm.setMode(m) }, label = { Text(m.label) })
                }
            }
        }

        SectionCard("Quick email", "Draft with AI, edit, then send through your Gmail.") {
            OutlinedTextField(
                value = email.to,
                onValueChange = { v -> vm.updateEmail { it.copy(to = v) } },
                label = { Text("To") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = email.instruction,
                onValueChange = { v -> vm.updateEmail { it.copy(instruction = v) } },
                label = { Text("What should it say?") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { vm.draftEmail() }, enabled = !email.loading) { Text("Draft with AI") }
                if (email.loading) CircularProgressIndicator(Modifier.padding(start = 4.dp), strokeWidth = 2.dp)
            }
            if (email.body.isNotBlank()) {
                OutlinedTextField(
                    value = email.subject,
                    onValueChange = { v -> vm.updateEmail { it.copy(subject = v) } },
                    label = { Text("Subject") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = email.body,
                    onValueChange = { v -> vm.updateEmail { it.copy(body = v) } },
                    label = { Text("Body") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 4
                )
                Button(onClick = { vm.sendEmail() }, enabled = !email.loading) { Text("Send email") }
            }
        }

        SectionCard("VIP contacts", "Used for prioritising tone and for the missed-call responder. Numbers never leave the device.") {
            var name by remember { mutableStateOf("") }
            var number by remember { mutableStateOf("") }
            vips.forEach { v ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${v.name.ifBlank { "(no name)" }}  ${v.number}", Modifier.weight(1f))
                    TextButton(onClick = { vm.removeVip(v) }) { Text("Remove") }
                }
            }
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(number, { number = it }, label = { Text("Phone number (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedButton(
                onClick = { vm.addVip(name, number); name = ""; number = "" },
                enabled = name.isNotBlank() || number.isNotBlank()
            ) { Text("Add VIP") }
        }

        SectionCard("Allowed group chats", "Group chats are ignored unless their name contains one of these.") {
            var group by remember { mutableStateOf("") }
            groups.forEach { g ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(g, Modifier.weight(1f))
                    TextButton(onClick = { vm.removeGroup(g) }) { Text("Remove") }
                }
            }
            OutlinedTextField(group, { group = it }, label = { Text("Group name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { vm.addGroup(group); group = "" }, enabled = group.isNotBlank()) { Text("Allow group") }
        }
    }
}

@Composable
private fun MessageItem(msg: CachedMessage, draft: AssistantViewModel.DraftState?, vm: AssistantViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("${msg.sender} · ${msg.appLabel}", style = MaterialTheme.typography.titleSmall)
        Text(msg.text, style = MaterialTheme.typography.bodyMedium)
        if (draft == null || (draft.text.isBlank() && !draft.loading)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { vm.draftReply(msg) }) { Text("Draft reply with AI") }
            }
            draft?.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        } else if (draft.loading) {
            CircularProgressIndicator(strokeWidth = 2.dp)
        } else {
            OutlinedTextField(
                value = draft.text,
                onValueChange = { vm.editDraft(msg.key, it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Your reply (edit freely)") },
                minLines = 2
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.sendDraft(msg) }, enabled = draft.text.isNotBlank()) { Text("Send") }
                TextButton(onClick = { vm.discardDraft(msg.key) }) { Text("Discard") }
            }
        }
    }
}
