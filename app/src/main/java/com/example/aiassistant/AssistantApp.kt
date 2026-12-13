package com.example.aiassistant

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.example.aiassistant.core.memory.MemoryConsolidatorWorker

object Channels {
    const val OVERLAY = "assistant_overlay"
    const val WORK = "assistant_work"

    fun ensure(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(OVERLAY, "Floating assistant", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown only while the floating assistant is switched on"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(WORK, "Background tasks", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Short background jobs such as missed-call replies"
            }
        )
    }
}

class AssistantApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Channels.ensure(this)
        MemoryConsolidatorWorker.schedule(this)
    }
}
