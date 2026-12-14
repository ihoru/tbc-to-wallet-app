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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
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
import su.iho.tbc2wallet.data.TxSource
import su.iho.tbc2wallet.parse.TbcNotificationParser
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit

/**
 * Payment codes: when incoming money carries a description in which your regex finds a code
 * (e.g. "SARAMZ" in "Description: SARAMZ"), that code is POSTed to your webhook, so a customer's
 * payment can be confirmed automatically. A TBC-to-TBC transfer has no description, only the
 * sender's name; that goes as "sender" with no code, for the server to match by name and amount.
 * Each transaction posts once: a payment that arrives both as a push and as an SMS is one
 * transaction, and the send sits on that one row.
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

    /** What to post for an incoming transfer: its code, or none when it goes by [sender] name alone. */
    data class Send(val code: String?, val sender: String?)

    /**
     * What [tx] posts, or null when nothing: the webhook is off, it isn't incoming money, or it has neither
     * a code in its description nor (with sends by name on) a sender's name. A send by name needs the SMS:
     * a push alone waits for it, as the SMS is how TBC confirms the transfer.
     */
    fun decide(settings: Settings, tx: TransactionEntity, sender: String? = senderOf(tx.rawText)): Send? {
        if (tx.kind != "INCOME" || validUrl(settings.webhookUrl) == null) return null
        codeFor(settings, tx.kind, tx.note)?.let { return Send(it, sender) }
        val bySms = tx.isFake || tx.source == TxSource.SMS || tx.alsoVia == TxSource.SMS
        return if (settings.webhookByName && sender != null && bySms) Send(null, sender) else null
    }

    /**
     * The person who sent the money: only a "Deposit Money" transfer names one. Other income has none,
     * even when the app gives it a label (a "Cash Deposit" is your own cash, not a customer).
     */
    fun senderOf(rawText: String): String? {
        val first = rawText.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        if (!first.startsWith("Deposit Money", ignoreCase = true)) return null
        return senderName(TbcNotificationParser.parse(rawText)?.counterParty)
    }

    /** The name as TBC wrote it, edges trimmed and inner runs of spaces made one; case and letters untouched. */
    fun senderName(name: String?): String? = name?.replace(Regex("\\s+"), " ")?.trim()?.ifEmpty { null }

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
        put("sender", tx.webhookSender)
        put("amount", tx.amount)
        put("currency", tx.currency)
        put("description", tx.note.orEmpty())
        put("date", payloadDate(tx))
        put("account", tx.accountLabel)
        put("source", tx.source.lowercase())
        put("id", tx.dedupKey)
        put("fake", JsonPrimitive(tx.isFake))
    }.toString()

    /**
     * When the transfer happened: TBC's own time, or for a message that only gives a date ("Deposit Money")
     * the moment it reached the phone, rather than noon or midnight of that date.
     */
    fun payloadDate(tx: TransactionEntity): String? {
        val dateOnly = TbcNotificationParser.parse(tx.rawText)?.time == null
        return if (dateOnly) Instant.ofEpochMilli(tx.receivedAt).truncatedTo(ChronoUnit.SECONDS).toString() else tx.recordDateUtc
    }

    /** The POST, with your Authorization value when one is saved. */
    fun request(url: String, auth: String?, json: String): Request = Request.Builder().url(url)
        .apply { if (!auth.isNullOrBlank()) header("Authorization", auth) }
        .post(json.toRequestBody("application/json; charset=utf-8".toMediaType()))
        .build()

    /**
     * The error message in a webhook's answer, a JSON body like {"status": "not_found", "message": "…"}:
     * its "message" (or "error", "detail", "error": {"message": …}, and last "status"). An empty or
     * non-JSON body says nothing, and the status code stands alone. Whitespace is collapsed and the
     * result kept to [MAX_ERROR] characters.
     */
    fun errorMessage(body: String?, contentType: String?): String? {
        val text = body?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (contentType?.contains("html", ignoreCase = true) == true) return null
        val obj = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
        val found = listOf("message", "error", "detail", "status").firstNotNullOfOrNull { key ->
            when (val v = obj[key]) {
                is JsonPrimitive -> v.contentOrNull?.takeIf { v.isString && it.isNotBlank() }
                is JsonObject -> (v["message"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                else -> null
            }
        } ?: return null
        val message = found.replace(Regex("\\s+"), " ").trim()
        return if (message.length <= MAX_ERROR) message else message.take(MAX_ERROR - 1) + "…"
    }

    private const val MAX_ERROR = 300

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
        val badAuth = auth != null && !Webhook.validHeaderValue(auth)
        var retry = false
        for (tx in dao.webhooksToSend()) {
            // Turned off (or broken) since it was queued: hold it as failed, so "Send again" can send it later.
            val off = when {
                url == null -> "Webhook is off in Settings"
                tx.webhookCode != null && Webhook.compile(settings.webhookRegex) == null -> "Webhook is off in Settings"
                tx.webhookCode == null && !settings.webhookByName -> "Sends by sender name are off in Settings"
                badAuth -> "The Authorization value has characters a header can't carry"
                else -> null
            }
            if (off != null || url == null) {
                dao.setWebhookResult(tx.dedupKey, Webhook.FAILED, off)
                continue
            }
            val (status, error) = try {
                val (code, said) = post(url, auth, Webhook.payload(tx))
                // What the webhook said about it, when it said something readable.
                val answer = "HTTP $code" + (said?.let { ": $it" } ?: "")
                when {
                    code in 200..299 -> Webhook.SENT to null
                    code == 401 || code == 403 -> Webhook.FAILED to "$answer · check the Authorization value in Settings"
                    code == 408 || code == 429 || code >= 500 -> { retry = true; Webhook.PENDING to "$answer · trying again" }
                    else -> Webhook.FAILED to answer
                }
            } catch (e: IOException) {
                retry = true
                Webhook.PENDING to "Network error (${e.message ?: e.javaClass.simpleName}), trying again"
            }
            Log.i(TAG, "${tx.webhookCode ?: tx.webhookSender}: $status ${error.orEmpty()}")
            dao.setWebhookResult(tx.dedupKey, status, error)
        }
        return if (retry) Result.retry() else Result.success()
    }

    /** The status code, and for a non-2xx answer the error message in its body. */
    private suspend fun post(url: String, auth: String?, json: String): Pair<Int, String?> = withContext(Dispatchers.IO) {
        client.newCall(Webhook.request(url, auth, json)).execute().use { r ->
            r.code to if (r.isSuccessful) null else Webhook.errorMessage(
                runCatching { r.peekBody(MAX_BODY).string() }.getOrNull(), r.header("Content-Type"),
            )
        }
    }

    companion object {
        private const val TAG = "Webhook"
        private const val MAX_BODY = 16 * 1024L
        private val client = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
