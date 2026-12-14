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
        Settings(app).webhookByName = true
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
        assertEquals("HTTP 503 · trying again", rows().single().webhookError)
        server.enqueue(MockResponse().setResponseCode(404).setHeader("Content-Type", "application/json")
            .setBody("""{"error": "No pending payment with code SARAMZ"}"""))
        assertEquals(ListenableWorker.Result.success(), runWorker())
        assertEquals(Webhook.FAILED, rows().single().webhookStatus)
        assertEquals("HTTP 404: No pending payment with code SARAMZ", rows().single().webhookError)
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

    @Test fun readsTheErrorMessageFromTheAnswer() {
        assertEquals("Amount mismatch", Webhook.errorMessage("""{"message":"Amount mismatch","code":42}""", "application/json"))
        assertEquals("Expired", Webhook.errorMessage("""{"error":{"message":"Expired"}}""", "application/json"))
        assertEquals("Пришло меньше, чем нужно: 60.00 GEL",
            Webhook.errorMessage("""{"status":"unavailable","message":"Пришло меньше, чем нужно: 60.00 GEL"}""", "application/json"))
        assertEquals("ambiguous", Webhook.errorMessage("""{"status":"ambiguous"}""", "application/json"))
        assertNull(Webhook.errorMessage("  Unknown\n code ", "text/plain"))   // not JSON: the status code says it
        assertNull(Webhook.errorMessage("""{"ok":false}""", "application/json"))
        assertNull(Webhook.errorMessage("<html><body>502 Bad Gateway</body></html>", "text/html"))
        assertNull(Webhook.errorMessage("", null))
        assertEquals(300, Webhook.errorMessage("""{"message":"${"x".repeat(1000)}"}""", null)!!.length)
    }

    private val deposit = "Deposit Money: 30.00 GEL\nTBC CARD\n14/12/2026\nNINO BERIDZE"
    private fun body() = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
    private fun str(o: kotlinx.serialization.json.JsonObject, k: String) = o[k]!!.jsonPrimitive.let { if (it is kotlinx.serialization.json.JsonNull) null else it.content }

    @Test fun depositSmsGoesBySenderName() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200))
        Ingest.handle(app, deposit, "sms:TBC SMS", now, now, source = TxSource.SMS)
        val row = rows().single()
        assertNull(row.webhookCode)
        assertEquals("NINO BERIDZE", row.webhookSender)
        runWorker()
        val body = body()
        assertNull(str(body, "code"))
        assertEquals("NINO BERIDZE", str(body, "sender"))
        assertEquals("", str(body, "description"))
        assertEquals("TBC CARD", str(body, "account"))
        // Only a date in the SMS: the moment it reached the phone, not noon or midnight.
        assertEquals(java.time.Instant.ofEpochMilli(row.receivedAt).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString(),
            str(body, "date"))
        assertEquals(Webhook.SENT, rows().single().webhookStatus)
    }

    @Test fun codeSendCarriesTheSenderAndAReceivedSmsHasNone() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200))
        Ingest.handle(app, sms, "sms:TBC SMS", now, now, source = TxSource.SMS)
        runWorker()
        val body = body()
        assertEquals("SARAMZ", str(body, "code"))
        assertNull(str(body, "sender"))
        assertEquals("2026-12-14T06:53:03Z", str(body, "date"))
    }

    @Test fun pushAloneWaitsForTheSmsThenGoesOnce() = runBlocking {
        Ingest.handle(app, deposit.replace("NINO BERIDZE", "NINO  BERIDZE"), "push-1", now, now)
        assertNull(rows().single().webhookStatus)   // no SMS yet: nothing goes
        Ingest.handle(app, deposit, "sms:TBC SMS", now + 1000, now + 1000, source = TxSource.SMS)
        val row = rows().single()
        assertEquals(Webhook.PENDING, row.webhookStatus)
        assertEquals("NINO BERIDZE", row.webhookSender)
        assertNull(row.webhookCode)
    }

    @Test fun pushNameJoinsTheCodeFromTheSms() = runBlocking {
        Ingest.handle(app, deposit.replace("30.00", "30.00"), "push-1", now, now)
        Ingest.handle(app, sms, "sms:TBC SMS", now, now, source = TxSource.SMS)
        val row = rows().single()
        assertEquals("SARAMZ", row.webhookCode)
        assertEquals("NINO BERIDZE", row.webhookSender)
    }

    @Test fun noSendByNameWhenTurnedOffOrWithoutAName() = runBlocking {
        Settings(app).webhookByName = false
        Ingest.handle(app, deposit, "sms:TBC SMS", now, now, source = TxSource.SMS)
        assertNull(rows().single().webhookStatus)
        Settings(app).webhookByName = true
        Ingest.handle(app, sms.replace("SARAMZ", "პირადი გადარიცხვა").replace("30.00", "12.00"), "sms:TBC SMS", now, now,
            source = TxSource.SMS)
        assertEquals(listOf(null, null), rows().map { it.webhookStatus })
    }

    @Test fun cashDepositHasNoSender() = runBlocking {
        Ingest.handle(app, "Cash Deposit: 500.00 USD\nTBC CARD\n12/09/2026", "sms:TBC SMS", now, now, source = TxSource.SMS)
        assertEquals("Cash Deposit", rows().single().counterParty)
        assertNull(rows().single().webhookStatus)
    }

    @Test fun fakeDepositGoesByNameMarkedFake() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"fake","message":"ok"}"""))
        Ingest.handle(app, deposit, "fake", now, now, fake = true)
        runWorker()
        val body = body()
        assertEquals("NINO BERIDZE", str(body, "sender"))
        assertEquals("true", str(body, "fake"))
    }

    @Test fun refusalShowsTheServersMessageAndSendAgainWorks() = runBlocking {
        Ingest.handle(app, deposit, "sms:TBC SMS", now, now, source = TxSource.SMS)
        server.enqueue(MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json")
            .setBody("""{"status":"ambiguous","message":"Несколько заявок на 30.00 GEL у NINO BERIDZE"}"""))
        assertEquals(ListenableWorker.Result.success(), runWorker())
        assertEquals("HTTP 409: Несколько заявок на 30.00 GEL у NINO BERIDZE", rows().single().webhookError)
        assertEquals(Webhook.FAILED, rows().single().webhookStatus)
        server.enqueue(MockResponse().setResponseCode(422))
        AppDatabase.get(app).dao().setWebhookResult(rows().single().dedupKey, Webhook.PENDING, null)   // "Send again"
        runWorker()
        assertEquals("HTTP 422", rows().single().webhookError)   // empty body: the code alone
        server.enqueue(MockResponse().setResponseCode(200))
        AppDatabase.get(app).dao().setWebhookResult(rows().single().dedupKey, Webhook.PENDING, null)
        runWorker()
        assertEquals(Webhook.SENT, rows().single().webhookStatus)
        assertNull(rows().single().webhookError)
    }

    @Test fun parsesDepositVariants() {
        fun sender(text: String) = Webhook.senderName(su.iho.tbc2wallet.parse.TbcNotificationParser.parse(text)!!.counterParty)
        assertEquals("NINO BERIDZE", sender("Deposit Money: 30.00 GEL\r\nTBC CARD\r\n\r\n14/12/2026\r\n  NINO   BERIDZE  \r\n"))
        assertEquals("NINO", sender("Deposit Money: 30.00 GEL\nTBC CARD\n14/12/2026\nNINO"))
        assertEquals("ნინო ბერიძე", sender("Deposit Money: 30.00 GEL\nTBC CARD\n14/12/2026\nნინო ბერიძე"))
        val p = su.iho.tbc2wallet.parse.TbcNotificationParser.parse("Deposit Money: 30.00 GEL\n\nTBC CARD\n14/12/2026\nNINO BERIDZE")!!
        assertEquals("TBC CARD", p.accountLabel)
        assertNull(p.time)
    }

    @Test fun authSchemeIsWrittenTheUsualWay() {
        assertEquals("Bearer abc-123", Webhook.normalizeAuth("  bearer   abc-123 "))
        assertEquals("Bearer abc-123", Webhook.normalizeAuth("Bearer abc-123"))
        assertEquals("abc-123", Webhook.normalizeAuth("abc-123"))
        assertNull(Webhook.normalizeAuth("  "))
        assertEquals("Bearer abcd…wxyz (26 chars)", Webhook.maskAuth("bearer abcdefghijklmnopqrstuvwxyz"))
        assertEquals("none", Webhook.maskAuth(null))
    }

    /** What the server sees from the app, header by header. */
    @Test fun exactRequestTheServerSees() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"fake","message":"ok"}"""))
        val answer = Webhook.post(server.url("/api/payment/sms").toString(), "bearer key-123", Webhook.testPayload())
        assertEquals(200, answer.code)
        val r = server.takeRequest()
        println("REQUEST ${r.requestLine}\n${r.headers}\n${r.body.readUtf8()}")
        assertEquals("Bearer key-123", r.getHeader("Authorization"))
        assertEquals("POST", r.method)
    }

    @Test fun redirectIsReportedNotFollowed() = runBlocking {
        Ingest.handle(app, sms, "sms:TBC SMS", now, now, source = TxSource.SMS)
        server.enqueue(MockResponse().setResponseCode(308).setHeader("Location", "https://www.example.com/hook"))
        assertEquals(ListenableWorker.Result.success(), runWorker())
        assertEquals(1, server.requestCount)
        assertEquals(Webhook.FAILED, rows().single().webhookStatus)
        assertEquals("HTTP 308: redirects to https://www.example.com/hook; put that address in Settings", rows().single().webhookError)
    }

    @Test fun nothingWithoutAMatchOrWhenOff() = runBlocking {
        Ingest.handle(app, sms.replace("SARAMZ", "პირადი გადარიცხვა"), "sms:TBC SMS", now, now, source = TxSource.SMS)
        assertNull(rows().single().webhookCode)
        Settings(app).webhookUrl = ""
        Ingest.handle(app, sms.replace("30.00", "31.00"), "sms:TBC SMS", now + 1, now + 1, source = TxSource.SMS)
        assertEquals(listOf(null, null), rows().map { it.webhookCode })
    }
}
