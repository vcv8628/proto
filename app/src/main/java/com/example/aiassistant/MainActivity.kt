package com.example.aiassistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.aiassistant.actions.GmailSender
import com.example.aiassistant.services.FloatingAssistantService
import com.example.aiassistant.ui.AssistantTheme
import com.example.aiassistant.ui.AssistantViewModel
import com.example.aiassistant.ui.SectionCard
import com.example.aiassistant.ui.dashboard.DashboardScreen
import com.example.aiassistant.ui.dashboard.MemoryScreen
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AssistantTheme { AssistantRoot() }
        }
    }
}

@Composable
private fun AssistantRoot(vm: AssistantViewModel = viewModel()) {
    val snackbar = remember { SnackbarHostState() }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { vm.notice.collect { snackbar.showSnackbar(it) } }

    val tabs = listOf("Setup" to "⚙️", "Dashboard" to "🏠", "Memory" to "🧠")
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { i, (label, icon) ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i },
                        icon = { Text(icon) },
                        label = { Text(label) }
                    )
                }
            }
        }
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (tab) {
                0 -> SetupScreen(vm)
                1 -> DashboardScreen(vm)
                else -> MemoryScreen(vm)
            }
        }
    }
}

@Composable
private fun SetupScreen(vm: AssistantViewModel) {
    val ctx = LocalContext.current
    val savedKey by vm.apiKey.collectAsState()
    val proScreen by vm.proScreen.collectAsState()
    val overlayRunning by FloatingAssistantService.running.collectAsState()
    var keyInput by rememberSaveable { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }

    val runtimePerms = buildList {
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        add(Manifest.permission.READ_PHONE_STATE)
        add(Manifest.permission.READ_CALL_LOG)
        add(Manifest.permission.SEND_SMS)
    }
    val runtimeOk = remember(tick) {
        runtimePerms.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }
    }
    val overlayOk = remember(tick) { Settings.canDrawOverlays(ctx) }
    val listenerOk = remember(tick) {
        NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
    }
    val gmailAccount = remember(tick) { GmailSender.signedInAccount(ctx) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    val signInLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        try {
            GoogleSignIn.getSignedInAccountFromIntent(result.data).getResult(ApiException::class.java)
            vm.say("Signed in to Google")
        } catch (e: ApiException) {
            vm.say("Google sign-in failed (code ${e.statusCode}). See README, section Gmail.")
        }
        tick++
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        SectionCard(
            "Gemini API key",
            if (savedKey.isBlank()) "Required. Create one at aistudio.google.com/apikey" else "A key is set. Paste a new one below to replace it."
        ) {
            OutlinedTextField(
                value = keyInput,
                onValueChange = { keyInput = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(if (savedKey.isBlank()) "Paste API key" else "Replace API key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.saveApiKey(keyInput); keyInput = "" }, enabled = keyInput.isNotBlank()) { Text("Save") }
                if (savedKey.isNotBlank()) OutlinedButton(onClick = { vm.saveApiKey("") }) { Text("Remove") }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Use Gemini 2.5 Pro for screen solving")
                    Text(
                        "Better at multi-step math, slower (up to 45 s).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = proScreen, onCheckedChange = { vm.setProScreen(it) })
            }
        }

        SectionCard("Permissions", "Everything is opt-in. Grant only what you want to use.") {
            PermissionRow(
                "Notifications, phone & SMS",
                "Missed-call detection and auto-reply by SMS.",
                runtimeOk
            ) { permissionLauncher.launch(runtimePerms.toTypedArray()) }
            PermissionRow(
                "Display over other apps",
                "Needed for the floating bubble.",
                overlayOk
            ) {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                )
            }
            PermissionRow(
                "Notification access",
                "Lets the assistant read and reply to WhatsApp/SMS notifications. On Android 13+ you may first need App info > ⋮ > Allow restricted settings.",
                listenerOk
            ) { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }

        SectionCard(
            "Floating assistant",
            "A draggable bubble over any app. The screen is captured once, only when you tap an action."
        ) {
            if (overlayRunning) {
                OutlinedButton(onClick = { FloatingAssistantService.stop(ctx) }) { Text("Turn OFF floating assistant") }
            } else {
                Button(
                    onClick = {
                        if (Settings.canDrawOverlays(ctx)) FloatingAssistantService.start(ctx)
                        else vm.say("Grant \"Display over other apps\" first.")
                    }
                ) { Text("Turn ON floating assistant") }
            }
        }

        SectionCard(
            "Gmail (optional)",
            if (gmailAccount != null) "Signed in as ${gmailAccount.email}" else "Needed only for sending email from the Dashboard."
        ) {
            if (gmailAccount != null) {
                OutlinedButton(onClick = {
                    GmailSender.signInClient(ctx).signOut().addOnCompleteListener { tick++ }
                }) { Text("Sign out") }
            } else {
                Button(onClick = { signInLauncher.launch(GmailSender.signInClient(ctx).signInIntent) }) {
                    Text("Sign in with Google")
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(title: String, description: String, granted: Boolean, onGrant: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (granted) Text("✓ On", color = MaterialTheme.colorScheme.primary)
        else OutlinedButton(onClick = onGrant) { Text("Grant") }
    }
}
