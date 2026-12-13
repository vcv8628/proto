package com.example.aiassistant.ui.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

sealed interface OverlayUiState {
    data class Bubble(val loading: Boolean = false) : OverlayUiState
    data object Menu : OverlayUiState
    data object Ask : OverlayUiState
    data class Answer(val title: String, val text: String, val isError: Boolean = false) : OverlayUiState
}

class OverlayActions(
    val onBubbleTap: () -> Unit,
    val onDrag: (Float, Float) -> Unit,
    val onSolve: () -> Unit,
    val onSummarize: () -> Unit,
    val onAskOpen: () -> Unit,
    val onAskText: (String) -> Unit,
    val onAskScreen: (String) -> Unit,
    val onCopy: (String) -> Unit,
    val onBackToBubble: () -> Unit,
    val onStopAssistant: () -> Unit
)

@Composable
fun FloatingOverlay(state: OverlayUiState, actions: OverlayActions) {
    MaterialTheme(colorScheme = darkColorScheme()) {
        when (state) {
            is OverlayUiState.Bubble -> BubbleView(state.loading, actions)
            OverlayUiState.Menu -> MenuPanel(actions)
            OverlayUiState.Ask -> AskPanel(actions)
            is OverlayUiState.Answer -> AnswerPanel(state, actions)
        }
    }
}

@Composable
private fun BubbleView(loading: Boolean, actions: OverlayActions) {
    Box(
        modifier = Modifier
            .size(56.dp)
            .background(MaterialTheme.colorScheme.primary, CircleShape)
            .pointerInput(Unit) { detectTapGestures(onTap = { actions.onBubbleTap() }) }
            .pointerInput(Unit) {
                detectDragGestures { change, drag ->
                    change.consume()
                    actions.onDrag(drag.x, drag.y)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(28.dp),
                color = MaterialTheme.colorScheme.onPrimary,
                strokeWidth = 3.dp
            )
        } else {
            Text("AI", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun MenuPanel(actions: OverlayActions) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Assistant", style = MaterialTheme.typography.titleMedium)
            Button(onClick = actions.onSolve, modifier = Modifier.fillMaxWidth()) { Text("Solve / Explain Screen") }
            Button(onClick = actions.onSummarize, modifier = Modifier.fillMaxWidth()) { Text("Summarize Screen") }
            Button(onClick = actions.onAskOpen, modifier = Modifier.fillMaxWidth()) { Text("Ask Custom Question") }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = actions.onBackToBubble) { Text("Close menu") }
                TextButton(onClick = actions.onStopAssistant) { Text("Turn off") }
            }
        }
    }
}

@Composable
private fun AskPanel(actions: OverlayActions) {
    var question by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Ask a question", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                placeholder = { Text("Type your question…") },
                maxLines = 4
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { actions.onAskText(question.trim()) },
                    enabled = question.isNotBlank()
                ) { Text("Ask") }
                OutlinedButton(
                    onClick = { actions.onAskScreen(question.trim()) },
                    enabled = question.isNotBlank()
                ) { Text("About screen") }
                TextButton(onClick = actions.onBackToBubble) { Text("Cancel") }
            }
        }
    }
}

@Composable
private fun AnswerPanel(state: OverlayUiState.Answer, actions: OverlayActions) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                state.title,
                style = MaterialTheme.typography.titleMedium,
                color = if (state.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            )
            Text(
                state.text,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                style = MaterialTheme.typography.bodyMedium
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!state.isError) {
                    OutlinedButton(onClick = { actions.onCopy(state.text) }) { Text("Copy") }
                }
                Button(onClick = actions.onBackToBubble) { Text("Close") }
            }
        }
    }
}
