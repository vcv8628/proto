package com.example.aiassistant.services

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf

/**
 * Detects a missed call: RINGING -> IDLE without passing through OFFHOOK.
 * A manifest receiver is used (instead of a TelephonyCallback in an always-on service) so no
 * background service has to stay alive, and because it also delivers the caller's number.
 */
class MissedCallReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        @Suppress("DEPRECATION")
        val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        when (state) {
            TelephonyManager.EXTRA_STATE_RINGING -> {
                val editor = prefs.edit()
                if (!prefs.getBoolean(KEY_RINGING, false)) {
                    editor.putBoolean(KEY_RINGING, true).putBoolean(KEY_ANSWERED, false).putString(KEY_NUMBER, "")
                }
                // The number may arrive in a second RINGING broadcast.
                if (!number.isNullOrBlank()) editor.putString(KEY_NUMBER, number)
                editor.apply()
            }
            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                if (prefs.getBoolean(KEY_RINGING, false)) prefs.edit().putBoolean(KEY_ANSWERED, true).apply()
            }
            TelephonyManager.EXTRA_STATE_IDLE -> {
                val wasRinging = prefs.getBoolean(KEY_RINGING, false)
                val answered = prefs.getBoolean(KEY_ANSWERED, false)
                val saved = prefs.getString(KEY_NUMBER, "").orEmpty()
                prefs.edit().clear().apply()
                if (wasRinging && !answered) {
                    val caller = saved.ifBlank { number.orEmpty() }
                    enqueue(context, caller)
                }
            }
        }
    }

    private fun enqueue(context: Context, number: String) {
        val request = OneTimeWorkRequestBuilder<MissedCallWorker>()
            .setInputData(workDataOf(MissedCallWorker.KEY_NUMBER to number))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "missed_call_${System.currentTimeMillis()}", ExistingWorkPolicy.APPEND_OR_REPLACE, request
        )
    }

    private companion object {
        const val PREFS = "call_state"
        const val KEY_RINGING = "ringing"
        const val KEY_ANSWERED = "answered"
        const val KEY_NUMBER = "number"
    }
}
