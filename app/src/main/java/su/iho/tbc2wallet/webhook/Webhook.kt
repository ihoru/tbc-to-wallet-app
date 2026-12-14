package su.iho.tbc2wallet.webhook

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import su.iho.tbc2wallet.data.AppDatabase
import su.iho.tbc2wallet.data.Settings
import su.iho.tbc2wallet.data.TransactionEntity
import su.iho.tbc2wallet.parse.TbcNotificationParser
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Payment codes: when incoming money carries a description in which your regex finds a code
 * (e.g. "SARAMZ" in "Description: SARAMZ"), that code is POSTed to your webhook, so a customer's
 * payment can be confirmed automatically. Each transaction posts once: a payment that arrives
 * both as a push and as an SMS is one transaction, and the code sits on that one row.
 */
object Webhook {
    /** webhookStatus values. */
    const val PENDING = "PENDING"   // still to post; also while retrying after a network or server error
    const val SENT = "SENT"         // the webhook answered 2xx
    const val FAILED = "FAILED"     // the webhook refused it (4xx); retried only when you tap Retry

    /** Null when [pattern] is blank or not a valid regex. */
    fun compile(pattern: String): Regex? = pattern.trim().takeIf { it.isNotEmpty() }?.let { runCatching { Regex(it) }.getOrNull() }

    /** Null unless [url] is an https address: Android blocks plain http for this app. */
    fun validUrl(url: String): String? = url.trim().takeIf { it.toHttpUrlOrNull()?.let { u -> u.isHttps || allowHttpForTests } == true }

    /** Tests talk to a plain-http MockWebServer. */
    internal var allowHttpForTests = false

    /** Whether [value] can go in an HTTP header: printable ASCII only (no pasted “smart” quotes or ellipses). */
    fun validHeaderValue(value: String): Boolean = value.all { it == '\t' || it in ' '..'~' }

    /** The regex's first group when it has one (and it matched), else the whole match. */
    fun extract(regex: Regex, description: String): String? {
        val m = regex.find(description) ?: return null
        val code = m.groupValues.getOrNull(1)?.takeIf { m.groups[1] != null } ?: m.value
        return code.trim().ifEmpty { null }
    }

    /** The code to post for [tx], or null when the webhook is off or this isn't incoming money with a matching description. */
    fun codeFor(settings: Settings, tx: TransactionEntity): String? = codeFor(settings, tx.kind, tx.note)

    /** The code a bank message's text carries, the same way [codeFor] finds it once the message is saved. */
    fun codeInText(settings: Settings, text: String): String? =
        TbcNotificationParser.parse(text)?.let { codeFor(settings, it.kind.name, it.note) }

    private fun codeFor(settings: Settings, kind: String?, note: String?): String? {
        if (kind != "INCOME") return null
        val note = note?.takeIf { it.isNotBlank() } ?: return null
        if (validUrl(settings.webhookUrl) == null) return null
        val regex = compile(settings.webhookRegex) ?: return null
        return extract(regex, note)
    }

    /** What the webhook receives. [id] stays the same on a retry, so the receiver can ignore repeats. */
    fun payload(tx: TransactionEntity): String = buildJsonObject {
        put("code", tx.webhookCode)
        put("amount", tx.amount)
        put("currency", tx.currency)
        put("description", tx.note)
        put("date", tx.recordDateUtc)
        put("account", tx.accountLabel)
        put("source", tx.source.lowercase())
        put("id", tx.dedupKey)
        put("fake", JsonPrimitive(tx.isFake))
    }.toString()

    /** The POST, with your Authorization value when one is saved. */
    fun request(url: String, auth: String?, json: String): Request = Request.Builder().url(url)
        .apply { if (!auth.isNullOrBlank()) header("Authorization", auth) }
        .post(json.toRequestBody("application/json; charset=utf-8".toMediaType()))
        .build()

    fun enqueue(context: Context) {
        val request = OneTimeWorkRequestBuilder<WebhookWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("webhook", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}

/** Posts every pending code; a network error or a 5xx/408/429 answer is retried with backoff. */
class WebhookWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val dao = AppDatabase.get(applicationContext).dao()
        val settings = Settings(applicationContext)
        val url = Webhook.validUrl(settings.webhookUrl)
        val auth = settings.webhookAuth
        // Turned off (or broken) since the code was queued: hold it as failed, so Resend can send it later.
        val off = when {
            url == null || Webhook.compile(settings.webhookRegex) == null -> "Webhook is off in Settings"
            auth != null && !Webhook.validHeaderValue(auth) -> "The Authorization value has characters a header can't carry"
            else -> null
        }
        var retry = false
        for (tx in dao.webhooksToSend()) {
            if (off != null || url == null) {
                dao.setWebhookResult(tx.dedupKey, Webhook.FAILED, off)
                continue
            }
            val (status, error) = try {
                val code = post(url, auth, Webhook.payload(tx))
                when {
                    code in 200..299 -> Webhook.SENT to null
                    code == 401 || code == 403 -> Webhook.FAILED to "HTTP $code: check the Authorization value in Settings"
                    code == 408 || code == 429 || code >= 500 -> { retry = true; Webhook.PENDING to "HTTP $code, trying again" }
                    else -> Webhook.FAILED to "HTTP $code"
                }
            } catch (e: IOException) {
                retry = true
                Webhook.PENDING to "Network error (${e.message ?: e.javaClass.simpleName}), trying again"
            }
            Log.i(TAG, "${tx.webhookCode}: $status ${error.orEmpty()}")
            dao.setWebhookResult(tx.dedupKey, status, error)
        }
        return if (retry) Result.retry() else Result.success()
    }

    private suspend fun post(url: String, auth: String?, json: String): Int = withContext(Dispatchers.IO) {
        client.newCall(Webhook.request(url, auth, json)).execute().use { it.code }
    }

    companion object {
        private const val TAG = "Webhook"
        private val client = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
