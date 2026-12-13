package com.example.aiassistant.core.memory

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.aiassistant.core.AssistantSettings
import com.example.aiassistant.core.ai.GeminiClient
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Rule 4: runs only while charging AND idle. Distils episodic logs into core facts,
 * decays unused facts and prunes expired memories.
 */
class MemoryConsolidatorWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val memory = MemoryManager.get(applicationContext)
        val key = AssistantSettings(applicationContext).apiKeyNow().trim()
        if (key.isNotBlank()) {
            try {
                memory.distillRecentLogs(GeminiClient(key))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Logs stay undistilled and are retried on the next run.
            }
        }
        memory.runDecayAndPrune()
        return Result.success()
    }

    companion object {
        private const val UNIQUE_NAME = "memory_consolidation"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<MemoryConsolidatorWorker>(24, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiresCharging(true)
                        .setRequiresDeviceIdle(true)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, request
            )
        }
    }
}
