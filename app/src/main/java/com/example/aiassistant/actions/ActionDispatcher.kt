package com.example.aiassistant.actions

import android.Manifest
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.example.aiassistant.core.memory.MemoryManager
import com.example.aiassistant.services.CachedMessage
import com.example.aiassistant.services.ReplyCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Routes AI decisions to WhatsApp/SMS-style inline replies, plain SMS, or Gmail. */
object ActionDispatcher {

    suspend fun sendReply(context: Context, msg: CachedMessage, text: String): Result<Unit> =
        withContext(Dispatchers.Default) {
            val clean = text.trim()
            if (clean.isBlank()) return@withContext Result.failure(IllegalArgumentException("Reply is empty."))
            val inputs = msg.action.remoteInputs
                ?: return@withContext Result.failure(IllegalStateException("This notification can no longer be replied to."))
            val free = inputs.filter { it.allowFreeFormInput }.ifEmpty { inputs.toList() }.toTypedArray()
            try {
                val results = Bundle()
                free.forEach { results.putCharSequence(it.resultKey, clean) }
                val fill = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                RemoteInput.addResultsToIntent(free, fill, results)
                ReplyCache.markSent(msg.key)
                msg.action.actionIntent.send(context, 0, fill)
                val memory = MemoryManager.get(context)
                memory.addTurn(msg.sender, fromUser = true, text = clean)
                memory.logEpisode(msg.appLabel.lowercase(), "Replied to ${msg.sender} via ${msg.appLabel}")
                Result.success(Unit)
            } catch (e: PendingIntent.CanceledException) {
                Result.failure(IllegalStateException("The notification was dismissed, so the reply can't be sent."))
            }
        }

    suspend fun sendSms(context: Context, number: String, text: String): Result<Unit> =
        withContext(Dispatchers.Default) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
                return@withContext Result.failure(SecurityException("SMS permission is not granted."))
            }
            if (number.isBlank() || text.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Missing number or text."))
            }
            try {
                @Suppress("DEPRECATION")
                val sms = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java)
                else SmsManager.getDefault()
                val parts = sms.divideMessage(text)
                if (parts.size > 1) sms.sendMultipartTextMessage(number, null, parts, null, null)
                else sms.sendTextMessage(number, null, text, null, null)
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun sendEmail(context: Context, to: String, subject: String, body: String): Result<Unit> {
        val result = GmailSender.send(context, to, subject, body)
        if (result.isSuccess) {
            MemoryManager.get(context).logEpisode("email", "Sent an email to $to: ${subject.take(60)}")
        }
        return result
    }
}
