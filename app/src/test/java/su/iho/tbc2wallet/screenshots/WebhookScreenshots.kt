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
import androidx.compose.ui.test.onNodeWithText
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
        dao.insertIfNew(income("a", "30.00", "SARAMZ", Webhook.SENT, null, now, "06:53:03").copy(alsoVia = TxSource.PUSH))
        dao.insertIfNew(income("b", "45.00", "KPLTQW", Webhook.PENDING, "Network error (timeout), trying again", now - 1, "06:20:00"))
        dao.insertIfNew(income("c", "15.00", "MDXRAB", Webhook.FAILED, "HTTP 404", now - 2, "05:41:10"))
        dao.insertIfNew(income("d", "60.00", null, null, null, now - 3, "05:02:00"))
        Unit
    }

    @Test fun activity() {
        app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("wallet_token_enc", "sample").commit()
        compose.setContent { MaterialTheme(colorScheme = lightColorScheme()) { App(MainViewModel(app)) } }
        compose.waitUntilAtLeastOneExists(hasText("Resend code"), 5_000)
        captureScreenRoboImage("$out/webhook-activity.png")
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
        captureScreenRoboImage("$out/webhook-settings-hide-sms.png")
    }
}
