package com.example.aiassistant.services

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.IBinder
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewTreeLifecycleOwner
import androidx.lifecycle.ViewTreeViewModelStoreOwner
import androidx.savedstate.ViewTreeSavedStateRegistryOwner
import com.example.aiassistant.Channels
import com.example.aiassistant.R
import com.example.aiassistant.core.AssistantSettings
import com.example.aiassistant.core.ai.GeminiClient
import com.example.aiassistant.core.ai.PromptBuilder
import com.example.aiassistant.core.friendly
import com.example.aiassistant.core.memory.MemoryManager
import com.example.aiassistant.core.utils.ImageOptimizer
import com.example.aiassistant.ui.overlay.FloatingOverlay
import com.example.aiassistant.ui.overlay.OverlayActions
import com.example.aiassistant.ui.overlay.OverlayUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Foreground service that owns the draggable bubble. Alive only while the user toggles it ON. */
class FloatingAssistantService : Service() {

    private enum class Kind { SOLVE, SUMMARIZE, CUSTOM }
    private data class ScreenTask(val kind: Kind, val question: String = "")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val owner = OverlayOwner()
    private lateinit var wm: WindowManager
    private lateinit var params: WindowManager.LayoutParams
    private var composeView: ComposeView? = null

    private var uiState: OverlayUiState by mutableStateOf(OverlayUiState.Bubble())
    private var bubbleX = 24
    private var bubbleY = 320
    private var pendingTask: ScreenTask? = null

    private val actions = OverlayActions(
        onBubbleTap = { if ((uiState as? OverlayUiState.Bubble)?.loading != true) setState(OverlayUiState.Menu) },
        onDrag = { dx, dy -> dragBubble(dx, dy) },
        onSolve = { requestCapture(ScreenTask(Kind.SOLVE)) },
        onSummarize = { requestCapture(ScreenTask(Kind.SUMMARIZE)) },
        onAskOpen = { setState(OverlayUiState.Ask) },
        onAskText = { q -> askText(q) },
        onAskScreen = { q -> requestCapture(ScreenTask(Kind.CUSTOM, q)) },
        onCopy = { text -> copy(text) },
        onBackToBubble = { setState(OverlayUiState.Bubble()) },
        onStopAssistant = { stopSelf() }
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        scope.launch { CaptureBus.events.collect { onCaptureResult(it) } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        Channels.ensure(this)
        ServiceCompat.startForeground(
            this, NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        )
        if (!android.provider.Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow \"Display over other apps\" first.", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }
        if (composeView == null) {
            addOverlay()
            _running.value = true
        }
        return START_STICKY
    }

    // ----------------------------------------------------------------- window
    private fun addOverlay() {
        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = bubbleX
            y = bubbleY
        }
        val view = ComposeView(this).apply {
            ViewTreeLifecycleOwner.set(this, owner)
            ViewTreeSavedStateRegistryOwner.set(this, owner)
            ViewTreeViewModelStoreOwner.set(this, owner)
            setContent { FloatingOverlay(state = uiState, actions = actions) }
        }
        composeView = view
        wm.addView(view, params)
        owner.resume()
    }

    private fun setState(state: OverlayUiState) {
        uiState = state
        val view = composeView ?: return
        val screen = resources.displayMetrics
        when (state) {
            is OverlayUiState.Bubble -> {
                params.width = WindowManager.LayoutParams.WRAP_CONTENT
                params.x = bubbleX
                params.y = bubbleY
                params.flags = FLAGS_PASSIVE
                params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED
            }
            else -> {
                params.width = (screen.widthPixels * 0.92f).toInt()
                params.x = (screen.widthPixels - params.width) / 2
                params.y = (screen.heightPixels * 0.08f).toInt()
                if (state == OverlayUiState.Ask) {
                    params.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL // focusable: keyboard works
                    params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                        WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                } else {
                    params.flags = FLAGS_PASSIVE
                    params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED
                }
            }
        }
        if (view.isAttachedToWindow) wm.updateViewLayout(view, params)
    }

    private fun dragBubble(dx: Float, dy: Float) {
        if (uiState !is OverlayUiState.Bubble) return
        val screen = resources.displayMetrics
        bubbleX = (bubbleX + dx.toInt()).coerceIn(0, screen.widthPixels - 56)
        bubbleY = (bubbleY + dy.toInt()).coerceIn(0, screen.heightPixels - 56)
        params.x = bubbleX
        params.y = bubbleY
        composeView?.let { if (it.isAttachedToWindow) wm.updateViewLayout(it, params) }
    }

    // ---------------------------------------------------------- screen assist
    private fun requestCapture(task: ScreenTask) {
        pendingTask = task
        startActivity(
            Intent(this, CaptureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        // Hide the bubble only after the consent activity has been launched.
        composeView?.visibility = View.INVISIBLE
        setState(OverlayUiState.Bubble(loading = true))
    }

    private suspend fun onCaptureResult(result: CaptureBus.Result) {
        composeView?.visibility = View.VISIBLE
        val task = pendingTask
        pendingTask = null
        if (task == null) {
            (result as? CaptureBus.Result.Success)?.bitmap?.recycle()
            return
        }
        when (result) {
            is CaptureBus.Result.Failure -> setState(OverlayUiState.Answer("Capture failed", result.message, true))
            is CaptureBus.Result.Success -> {
                setState(OverlayUiState.Bubble(loading = true))
                val optimized = withContext(Dispatchers.Default) { ImageOptimizer.optimize(result.bitmap) }
                solve(task, optimized)
            }
        }
    }

    private suspend fun solve(task: ScreenTask, image: ImageOptimizer.Optimized) {
        val settings = AssistantSettings(this)
        val key = settings.apiKeyNow()
        if (key.isBlank()) {
            setState(OverlayUiState.Answer("API key missing", "Open the app and add your Gemini API key in Setup.", true))
            return
        }
        val prompt = when (task.kind) {
            Kind.SOLVE -> PromptBuilder.SOLVE_PROMPT
            Kind.SUMMARIZE -> PromptBuilder.SUMMARIZE_PROMPT
            Kind.CUSTOM -> PromptBuilder.customScreenPrompt(task.question)
        }
        val model = if (settings.proScreenNow()) GeminiClient.Model.PRO else GeminiClient.Model.FLASH
        val result = GeminiClient(key).generateWithImage(
            prompt = prompt,
            imageBytes = image.bytes,
            mimeType = image.mimeType,
            system = PromptBuilder.SCREEN_SYSTEM,
            model = model
        )
        result.fold(
            onSuccess = { text ->
                val title = when (task.kind) {
                    Kind.SOLVE -> "Solution"
                    Kind.SUMMARIZE -> "Summary"
                    Kind.CUSTOM -> "Answer"
                }
                setState(OverlayUiState.Answer(title, text))
                MemoryManager.get(this).logEpisode("screen", "Used screen assist ($title)")
            },
            onFailure = { setState(OverlayUiState.Answer("Couldn't get an answer", it.friendly(), true)) }
        )
    }

    private fun askText(question: String) {
        setState(OverlayUiState.Bubble(loading = true))
        scope.launch {
            val key = AssistantSettings(this@FloatingAssistantService).apiKeyNow()
            if (key.isBlank()) {
                setState(OverlayUiState.Answer("API key missing", "Open the app and add your Gemini API key in Setup.", true))
                return@launch
            }
            GeminiClient(key).generateText(
                prompt = question,
                system = PromptBuilder.SCREEN_SYSTEM,
                maxOutputTokens = 1024
            ).fold(
                onSuccess = { setState(OverlayUiState.Answer("Answer", it)) },
                onFailure = { setState(OverlayUiState.Answer("Couldn't get an answer", it.friendly(), true)) }
            )
        }
    }

    private fun copy(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("assistant answer", text))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------ foreground
    private fun buildNotification(): Notification {
        val stop = PendingIntent.getService(
            this, 0,
            Intent(this, FloatingAssistantService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, Channels.OVERLAY)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Floating assistant is on")
            .setContentText("Tap the bubble in any app. Nothing is recorded until you ask.")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "Turn off", stop)
            .build()
    }

    override fun onDestroy() {
        _running.value = false
        scope.cancel()
        composeView?.let { runCatching { wm.removeView(it) } }
        composeView = null
        owner.destroy()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.example.aiassistant.action.STOP_OVERLAY"
        private const val NOTIF_ID = 1001
        private const val FLAGS_PASSIVE =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, FloatingAssistantService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingAssistantService::class.java))
        }
    }
}
