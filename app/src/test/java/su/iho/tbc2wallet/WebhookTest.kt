package su.iho.tbc2wallet

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import su.iho.tbc2wallet.data.AppDatabase
import su.iho.tbc2wallet.data.Settings
import su.iho.tbc2wallet.data.TxSource
import su.iho.tbc2wallet.data.TxStatus
import su.iho.tbc2wallet.ingest.Ingest
import su.iho.tbc2wallet.webhook.Webhook
import su.iho.tbc2wallet.webhook.WebhookWorker

/** A payment code in an incoming transfer's description is posted to the webhook once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WebhookTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val now = java.time.Instant.parse("2026-12-14T06:54:00Z").toEpochMilli()
    private val sms = "Received Amount: 30.00 GEL\nGE61TB****0007\n2026/12/14 10:53:03\nDescription: SARAMZ"
    private val push = "Deposit Money: 30.00 GEL\nTBC CARD\n14/12/2026"
    private lateinit var server: MockWebServer

    @Before fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        java.util.concurrent.Executors.newSingleThreadExecutor().submit { AppDatabase.get(app).clearAllTables() }.get()
        server = MockWebServer().apply { start() }
        Webhook.allowHttpForTests = true   // MockWebServer speaks plain http
        Settings(app).webhookUrl = server.url("/confirm").toString()
        Settings(app).webhookRegex = "^([A-Z]{6})$"
        Settings(app).webhookAuth = null
    }

    @After fun tearDown() { server.shutdown(); Webhook.allowHttpForTests = false }

    private fun rows() = runBlocking { AppDatabase.get(app).dao().observeTransactions().first() }
    private fun runWorker() = runBlocking { TestListenableWorkerBuilder<WebhookWorker>(app).build().doWork() }

    @Test fun extractsGroupOrWholeMatch() {
        assertEquals("SARAMZ", Webhook.extract(Regex("^([A-Z]{6})$"), "SARAMZ"))
        assertEquals("AB12", Webhook.extract(Regex("""order (\w+)"""), "pay for order AB12 thanks"))
        assertEquals("AB12", Webhook.extract(Regex("""[A-Z]{2}\d{2}"""), "x AB12 y"))
        assertNull(Webhook.extract(Regex("^([A-Z]{6})$"), "პირადი გადარიცხვა"))
        assertNull(Webhook.compile("(unclosed"))
        assertNull(Webhook.validUrl("example.com/hook"))
        Webhook.allowHttpForTests = false
        assertNull(Webhook.validUrl("http://example.com/hook"))
        assertEquals("https://example.com/hook", Webhook.validUrl(" https://example.com/hook "))
        assertEquals(false, Webhook.validHeaderValue("Bearer abc…"))
        assertEquals(true, Webhook.validHeaderValue("Bearer abc-123_x"))
    }

    @Test fun smsCodeIsPostedOnce() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200))
        Ingest.handle(app, sms, "sms:TBC SMS", now, now, source = TxSource.SMS)
        Ingest.handle(app, push, "push-1", now, now)   // the same payment as a push
        Ingest.handle(app, sms, "sms:TBC SMS", now, now, source = TxSource.SMS)   // and a re-delivered SMS
        val row = rows().single()
        assertEquals("SARAMZ", row.webhookCode)
        assertEquals(ListenableWorker.Result.success(), runWorker())
        assertEquals(1, server.requestCount)
        val request = server.takeRequest()
        assertNull(request.getHeader("Authorization"))
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("SARAMZ", body["code"]!!.jsonPrimitive.content)
        assertEquals("30.00", body["amount"]!!.jsonPrimitive.content)
        assertEquals("GEL", body["currency"]!!.jsonPrimitive.content)
        assertEquals(row.dedupKey, body["id"]!!.jsonPrimitive.content)
        assertEquals(Webhook.SENT, rows().single().webhookStatus)
        runWorker()
        assertEquals(1, server.requestCount)
    }

    @Test fun pushFirstGetsTheCodeFromTheLaterSms() = runBlocking {
        Ingest.handle(app, push, "push-1", now, now)
        assertNull(rows().single().webhookCode)
        val stale = rows().single()   // read by the Wallet sync before the SMS lands
        Ingest.handle(app, sms, "sms:TBC SMS", now, now, source = TxSource.SMS)
        assertEquals("SARAMZ", rows().single().webhookCode)
        // The Wallet sync saving its stale copy leaves the code queued.
        AppDatabase.get(app).dao().upsertTx(stale.copy(status = TxStatus.SENT, walletRecordId = "r1"))
        assertEquals(Webhook.PENDING, rows().single().webhookStatus)
    }

    @Test fun serverErrorRetriesAndRefusalWaitsForYou() = runBlocking {
        Ingest.handle(app, sms, "sms:TBC SMS", now, now, source = TxSource.SMS)
        server.enqueue(MockResponse().setResponseCode(503))
        assertEquals(ListenableWorker.Result.retry(), runWorker())
        assertEquals(Webhook.PENDING, rows().single().webhookStatus)
        server.enqueue(MockResponse().setResponseCode(404))
        assertEquals(ListenableWorker.Result.success(), runWorker())
        assertEquals(Webhook.FAILED, rows().single().webhookStatus)
        assertEquals("HTTP 404", rows().single().webhookError)
    }

    @Test fun sendsTheAuthorizationHeader() {
        // The saved value is Keystore-encrypted, which Robolectric lacks, so the request is checked directly.
        val r = Webhook.request("https://example.com/hook", "Bearer s3cret", "{}")
        assertEquals("Bearer s3cret", r.header("Authorization"))
        assertEquals("POST", r.method)
        assertNull(Webhook.request("https://example.com/hook", null, "{}").header("Authorization"))
    }

    @Test fun queuedCodeIsHeldWhenTheWebhookIsTurnedOff() = runBlocking {
        Ingest.handle(app, sms, "sms:TBC SMS", now, now, source = TxSource.SMS)
        Settings(app).webhookRegex = ""
        assertEquals(ListenableWorker.Result.success(), runWorker())
        assertEquals(0, server.requestCount)
        assertEquals(Webhook.FAILED, rows().single().webhookStatus)
        assertEquals("Webhook is off in Settings", rows().single().webhookError)
    }

    @Test fun findsTheCodeInRawSmsText() {
        val settings = Settings(app)
        assertEquals("SARAMZ", Webhook.codeInText(settings, sms))
        assertNull(Webhook.codeInText(settings, sms.replace("SARAMZ", "პირადი გადარიცხვა")))
        assertNull(Webhook.codeInText(settings, "Sms Code: 1234"))
        settings.webhookRegex = ""
        assertNull(Webhook.codeInText(settings, sms))
    }

    @Test fun nothingWithoutAMatchOrWhenOff() = runBlocking {
        Ingest.handle(app, sms.replace("SARAMZ", "პირადი გადარიცხვა"), "sms:TBC SMS", now, now, source = TxSource.SMS)
        assertNull(rows().single().webhookCode)
        Settings(app).webhookUrl = ""
        Ingest.handle(app, sms.replace("30.00", "31.00"), "sms:TBC SMS", now + 1, now + 1, source = TxSource.SMS)
        assertEquals(listOf(null, null), rows().map { it.webhookCode })
    }
}
