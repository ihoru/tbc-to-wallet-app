package su.iho.tbc2wallet.screenshots

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.thread
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import su.iho.tbc2wallet.App
import su.iho.tbc2wallet.MainViewModel
import su.iho.tbc2wallet.data.AppDatabase
import su.iho.tbc2wallet.data.TransactionEntity
import su.iho.tbc2wallet.data.TxSource
import su.iho.tbc2wallet.data.TxStatus
import su.iho.tbc2wallet.ingest.TbcNotificationListener
import su.iho.tbc2wallet.webhook.Webhook

/** Payment webhook: its settings, and each payment's code and status in Activity. Run with -Pscreenshots. */
@OptIn(ExperimentalTestApi::class, ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xhdpi")
class WebhookScreenshots {
    @get:Rule val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val db by lazy { AppDatabase.get(app) }
    private val out = "build/outputs/roborazzi"

    private fun income(key: String, amount: String, code: String?, status: String?, error: String?, at: Long, time: String) =
        TransactionEntity(
            dedupKey = key, kind = "INCOME", amount = amount, currency = "GEL", counterParty = null, note = code ?: "პირადი გადარიცხვა",
            accountLabel = "GE61TB****0007", cardLast4 = null, recordDateUtc = "2026-12-14T${time}Z",
            rawText = "Received Amount: $amount GEL\nGE61TB****0007\n2026/12/14\nDescription: ${code ?: "პირადი გადარიცხვა"}",
            status = TxStatus.SENT, walletRecordId = "r$key", categorySource = "NONE", receivedAt = at, source = TxSource.SMS,
            webhookCode = code, webhookStatus = status, webhookError = error,
        )

    @Before fun seed() = runBlocking {
        thread { db.clearAllTables() }.join()
        val me = ComponentName(app, TbcNotificationListener::class.java).flattenToString()
        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", me)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.RECEIVE_SMS)
        val dao = db.dao()
        val now = System.currentTimeMillis()
        val deposit = "Deposit Money: 30.00 GEL\nTBC CARD\n14/12/2026\nNINO BERIDZE"
        dao.insertIfNew(TransactionEntity(
            dedupKey = "n", kind = "INCOME", amount = "30.00", currency = "GEL", counterParty = "NINO BERIDZE", accountLabel = "TBC CARD",
            cardLast4 = null, recordDateUtc = "2026-12-14T08:31:40Z", rawText = deposit, status = TxStatus.SENT, walletRecordId = "rn",
            categorySource = "NONE", receivedAt = now + 1, source = TxSource.SMS, alsoVia = TxSource.PUSH,
            webhookSender = "NINO BERIDZE", webhookStatus = Webhook.SENT,
        ))
        dao.insertIfNew(TransactionEntity(
            dedupKey = "m", kind = "INCOME", amount = "60.00", currency = "GEL", counterParty = "GIORGI KAPANADZE", accountLabel = "TBC CARD",
            cardLast4 = null, recordDateUtc = "2026-12-14T07:58:00Z", rawText = deposit, status = TxStatus.SENT, walletRecordId = "rm",
            categorySource = "NONE", receivedAt = now, source = TxSource.SMS, webhookSender = "GIORGI KAPANADZE",
            webhookStatus = Webhook.FAILED, webhookError = "HTTP 404: Неизвестный отправитель GIORGI KAPANADZE: укажи имя в банке у участника",
        ))
        dao.insertIfNew(income("a", "30.00", "SARAMZ", Webhook.SENT, null, now - 1, "06:53:03"))
        dao.insertIfNew(income("b", "45.00", "KPLTQW", Webhook.PENDING, "HTTP 503 · trying again", now - 2, "06:20:00"))
        dao.insertIfNew(income("c", "15.00", "MDXRAB", Webhook.FAILED, "HTTP 422: Пришло меньше, чем нужно: 20.00 GEL", now - 3, "05:41:10"))
        Unit
    }

    @Test fun activity() {
        app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("wallet_token_enc", "sample").commit()
        compose.setContent { MaterialTheme(colorScheme = lightColorScheme()) { App(MainViewModel(app)) } }
        compose.waitUntilAtLeastOneExists(hasText("NINO BERIDZE"), 5_000)
        captureScreenRoboImage("$out/webhook-activity.png")
        compose.onAllNodesWithContentDescription("Copy sender name")[0].performClick()
        val clip = app.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!
        org.junit.Assert.assertEquals("NINO BERIDZE", clip.getItemAt(0).text.toString())
    }

    @Test fun settings() {
        app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().remove("wallet_token_enc")
            .putString("webhook_url", "https://example.com/payments/confirm").putString("webhook_regex", "^([A-Z0-9]{6})$")
            .putString("webhook_auth_enc", "sample").commit()
        compose.setContent { MaterialTheme(colorScheme = lightColorScheme()) { App(MainViewModel(app)) } }
        compose.waitUntilAtLeastOneExists(hasText("Save webhook"), 5_000)
        compose.onNodeWithText("Try a description").performTextInput("SARAMZ")
        compose.onNodeWithText("Save webhook").performScrollTo()
        compose.waitForIdle()
        captureScreenRoboImage("$out/webhook-settings.png")
        compose.onNodeWithText("TBC app package").performScrollTo()
        compose.waitForIdle()
        captureScreenRoboImage("$out/webhook-settings-toggles.png")
    }

    /** "Send test request": the server's answer, where it went and the Authorization value with its secret hidden. */
    @Test fun testRequest() {
        val server = okhttp3.mockwebserver.MockWebServer().apply { start() }
        server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json")
            .setBody("""{"status":"fake","message":"Проверочный перевод: ничего не подтверждено"}"""))
        Webhook.allowHttpForTests = true
        try {
            app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().remove("wallet_token_enc")
                .putString("webhook_url", server.url("/api/payment/sms").toString()).putString("webhook_regex", "^([A-Z0-9]{6})$").commit()
            compose.setContent { MaterialTheme(colorScheme = lightColorScheme()) { App(MainViewModel(app)) } }
            compose.waitUntilAtLeastOneExists(hasText("Send test request"), 5_000)
            compose.onNodeWithText("Authorization header").performTextInput("bearer abcdEXAMPLEkeyEXAMPLEkey12wxyz")
            compose.onNodeWithText("Send test request").performScrollTo().performClick()
            compose.waitUntilAtLeastOneExists(androidx.compose.ui.test.hasText("HTTP 200", substring = true), 10_000)
            compose.onNode(androidx.compose.ui.test.hasText("HTTP 200", substring = true)).performScrollTo()
            compose.waitForIdle()
            captureScreenRoboImage("$out/webhook-test-request.png")
        } finally {
            Webhook.allowHttpForTests = false
            server.shutdown()
        }
    }
}
