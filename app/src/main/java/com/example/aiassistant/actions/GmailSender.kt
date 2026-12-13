package com.example.aiassistant.actions

import android.content.Context
import android.util.Base64
import com.google.android.gms.auth.GoogleAuthException
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.UserRecoverableAuthException
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** OAuth2 + Gmail REST API (users.messages.send) background sender. */
object GmailSender {
    private const val SCOPE_URL = "https://www.googleapis.com/auth/gmail.send"

    fun signInClient(context: Context): GoogleSignInClient {
        val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope(SCOPE_URL))
            .build()
        return GoogleSignIn.getClient(context, options)
    }

    fun signedInAccount(context: Context): GoogleSignInAccount? =
        GoogleSignIn.getLastSignedInAccount(context)?.takeIf {
            GoogleSignIn.hasPermissions(it, Scope(SCOPE_URL))
        }

    suspend fun send(context: Context, to: String, subject: String, body: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val account = signedInAccount(context)
                ?: return@withContext Result.failure(IllegalStateException("Sign in with Google first (Setup tab)."))
            val androidAccount = account.account
                ?: return@withContext Result.failure(IllegalStateException("Google account unavailable. Sign in again."))
            if (to.any { it == '\r' || it == '\n' } || subject.any { it == '\r' || it == '\n' }) {
                return@withContext Result.failure(IllegalArgumentException("Invalid characters in address or subject."))
            }
            try {
                var token = GoogleAuthUtil.getToken(context, androidAccount, "oauth2:$SCOPE_URL")
                var code = post(token, buildRaw(to, subject, body))
                if (code == 401) { // stale token: refresh once
                    GoogleAuthUtil.clearToken(context, token)
                    token = GoogleAuthUtil.getToken(context, androidAccount, "oauth2:$SCOPE_URL")
                    code = post(token, buildRaw(to, subject, body))
                }
                if (code in 200..299) Result.success(Unit)
                else Result.failure(IOException("Gmail rejected the message (HTTP $code)."))
            } catch (e: UserRecoverableAuthException) {
                Result.failure(IllegalStateException("Google needs your consent again. Sign out and sign in from Setup."))
            } catch (e: GoogleAuthException) {
                Result.failure(IllegalStateException("Google authorization failed: ${e.message}"))
            } catch (e: IOException) {
                Result.failure(e)
            }
        }

    private fun buildRaw(to: String, subject: String, body: String): String {
        val encodedSubject = "=?UTF-8?B?" +
            Base64.encodeToString(subject.toByteArray(Charsets.UTF_8), Base64.NO_WRAP) + "?="
        val encodedBody = Base64.encodeToString(body.toByteArray(Charsets.UTF_8), Base64.DEFAULT)
        val mime = buildString {
            append("To: ").append(to).append("\r\n")
            append("Subject: ").append(encodedSubject).append("\r\n")
            append("MIME-Version: 1.0\r\n")
            append("Content-Type: text/plain; charset=UTF-8\r\n")
            append("Content-Transfer-Encoding: base64\r\n\r\n")
            append(encodedBody)
        }
        return Base64.encodeToString(
            mime.toByteArray(Charsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }

    private fun post(token: String, raw: String): Int {
        val conn = (URL("https://gmail.googleapis.com/gmail/v1/users/me/messages/send")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 15_000
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        try {
            conn.outputStream.use { it.write(JSONObject().put("raw", raw).toString().toByteArray(Charsets.UTF_8)) }
            return conn.responseCode
        } finally {
            conn.disconnect()
        }
    }
}
