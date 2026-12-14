package su.iho.tbc2wallet

import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.widget.Toast
import android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.lifecycle.compose.LifecycleResumeEffect
import su.iho.tbc2wallet.categorize.CategoryTree
import su.iho.tbc2wallet.data.AccountEntity
import su.iho.tbc2wallet.categorize.AppliesTo
import su.iho.tbc2wallet.categorize.CategoryResolver
import su.iho.tbc2wallet.categorize.MatchType
import su.iho.tbc2wallet.categorize.UserRule
import su.iho.tbc2wallet.categorize.matches
import su.iho.tbc2wallet.parse.TxKind
import su.iho.tbc2wallet.ingest.Reversals
import su.iho.tbc2wallet.categorize.RuleClash
import su.iho.tbc2wallet.categorize.RuleClashes
import su.iho.tbc2wallet.data.CategoryEntity
import su.iho.tbc2wallet.data.LearnedEntity
import su.iho.tbc2wallet.data.displayName
import su.iho.tbc2wallet.data.labelIdList
import su.iho.tbc2wallet.data.labelNameList
import su.iho.tbc2wallet.data.toUserRule
import su.iho.tbc2wallet.data.TransactionEntity
import su.iho.tbc2wallet.data.TxSource
import su.iho.tbc2wallet.data.TxStatus
import su.iho.tbc2wallet.data.UserRuleEntity
import su.iho.tbc2wallet.sync.SyncWorker
import su.iho.tbc2wallet.webhook.Webhook
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        SyncWorker.schedulePeriodic(this)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                App(vm)
            }
        }
    }
}

private enum class Tab(val label: String) { ACTIVITY("Activity"), RULES("Rules"), SETTINGS("Settings") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun App(vm: MainViewModel) { // internal for the screenshot tests
    var tab by rememberSaveable { mutableStateOf(if (vm.settings.hasToken) Tab.ACTIVITY else Tab.SETTINGS) }
    var ruleDraft by remember { mutableStateOf<UserRuleEntity?>(null) } // non-null = rule dialog open; id 0 = new rule
    var ruleSource by remember { mutableStateOf<TransactionEntity?>(null) } // the Activity card a new rule is made from
    var simulating by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val message by vm.message.collectAsState()
    val busy by vm.busy.collectAsState()

    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); vm.clearMessage() }
    }

    val backfill by vm.backfill.collectAsState()
    Scaffold(
        // While the older-records list covers the app, TalkBack and Switch Access shouldn't reach what's under it.
        modifier = if (backfill != null) Modifier.clearAndSetSemantics {} else Modifier,
        topBar = { TopAppBar(title = { Text("TBC → Wallet") }) },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t, onClick = { tab = t }, label = { Text(t.label) },
                        icon = {
                            Icon(
                                when (t) { Tab.ACTIVITY -> Icons.AutoMirrored.Filled.List; Tab.RULES -> Icons.Default.Edit; Tab.SETTINGS -> Icons.Default.Settings },
                                contentDescription = null,
                            )
                        },
                    )
                }
            }
        },
        floatingActionButton = {
            if (tab == Tab.RULES) FloatingActionButton(onClick = { ruleSource = null; ruleDraft = newRule("") }) { Icon(Icons.Default.Add, "Add rule") }
            if (tab == Tab.ACTIVITY) ExtendedFloatingActionButton(
                onClick = { simulating = true },
                icon = { Icon(Icons.Default.Add, null) },
                text = { Text("Fake") },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            when (tab) {
                Tab.ACTIVITY -> ActivityScreen(vm, onMakeRule = { tx -> ruleSource = tx; ruleDraft = newRule(tx.counterParty.orEmpty(), tx.kind) })
                Tab.RULES -> RulesScreen(vm, onEdit = { ruleSource = null; ruleDraft = it })
                Tab.SETTINGS -> SettingsScreen(vm)
            }
        }
    }

    ruleDraft?.let { draft ->
        RuleDialog(vm, initial = draft, source = ruleSource, onDismiss = { ruleDraft = null; ruleSource = null })
    }
    backfill?.let { b ->
        // Drawn over the whole app (status bar to navigation bar), above the Scaffold.
        BackfillScreen(
            b, vm.categories.collectAsState().value,
            onToggle = vm::toggleBackfill, onCheckAll = vm::checkAllBackfill,
            onApply = { vm.applyBackfill() }, onDismiss = vm::closeBackfill,
        )
    }
    if (simulating) FakeNotificationDialog(
        onSubmit = { vm.simulateNotification(it); simulating = false },
        onDismiss = { simulating = false },
    )
}

// New rules cover expenses unless they're made from an income transaction.
private fun newRule(pattern: String, kind: String? = null) = UserRuleEntity(
    pattern = pattern, matchType = "EXACT", appliesTo = if (kind == "INCOME") "INCOME" else "EXPENSE",
    categoryId = "", categoryName = "",
)

// ---------------------------------------------------------------- Activity

private val dateFmt = DateTimeFormatter.ofPattern("dd MMM HH:mm")

@Composable
private fun ActivityScreen(vm: MainViewModel, onMakeRule: (TransactionEntity) -> Unit) {
    val txs by vm.transactions.collectAsState()
    if (txs.isEmpty()) {
        EmptyState("No TBC transactions yet.\nThey'll appear here as notifications arrive.\nTap Fake to try one by hand.")
        return
    }
    var deleting by remember { mutableStateOf<TransactionEntity?>(null) }
    // Extra bottom space so the Fake button never covers the last card's actions.
    LazyColumn(contentPadding = PaddingValues(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 88.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(txs, key = { it.dedupKey }) { tx ->
            SwipeToDelete(onSwiped = { deleting = tx }) { TransactionCard(tx, vm, onMakeRule) }
        }
    }
    deleting?.let { tx ->
        DeleteTransactionDialog(tx, onConfirm = { vm.deleteTransaction(tx); deleting = null }, onDismiss = { deleting = null })
    }
}

/** Swiping either way asks [onSwiped] to confirm; the card springs back until the row is really gone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeToDelete(onSwiped: () -> Unit, content: @Composable () -> Unit) {
    // The swipe state outlives recompositions, so read the latest callback (and the row it captured).
    val currentOnSwiped by rememberUpdatedState(onSwiped)
    val state = rememberSwipeToDismissBoxState(confirmValueChange = {
        if (it != SwipeToDismissBoxValue.Settled) currentOnSwiped()
        false
    })
    SwipeToDismissBox(
        state = state,
        backgroundContent = {
            val start = state.dismissDirection == SwipeToDismissBoxValue.StartToEnd
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer, CardDefaults.shape).padding(horizontal = 20.dp),
                contentAlignment = if (start) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                Icon(Icons.Default.Delete, contentDescription = "Delete", tint = MaterialTheme.colorScheme.onErrorContainer)
            }
        },
    ) { content() }
}

@Composable
private fun DeleteTransactionDialog(tx: TransactionEntity, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val what = tx.counterParty ?: if (tx.status == TxStatus.UNPARSED) "this unreadable notification" else "this transaction"
    val consequence = when {
        tx.kind == TxKind.REVERSAL.name -> when (tx.status) {
            TxStatus.REVERSED -> "The charge it cancelled stays removed."
            TxStatus.NO_MATCH, TxStatus.IGNORED -> "Nothing changes in Wallet."
            else -> "The charge it cancels stays where it is, in Wallet too."
        }
        tx.walletRecordId != null -> "The record already in Wallet stays there; delete it in Wallet if you want it gone too."
        tx.status in setOf(TxStatus.PENDING, TxStatus.NEEDS_ACCOUNT, TxStatus.FAILED) -> "It hasn't reached Wallet yet, and the app stops trying to send it."
        else -> "Nothing changes in Wallet."
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete from this list?") },
        text = { Text("This removes $what from the app's activity list only. $consequence") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TransactionCard(tx: TransactionEntity, vm: MainViewModel, onMakeRule: (TransactionEntity) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (tx.status == TxStatus.UNPARSED) {
                Text("Couldn't read this notification", style = MaterialTheme.typography.titleSmall)
                Text(tx.rawText, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            } else if (tx.kind == TxKind.REVERSAL.name) {
                ReversalDetails(tx, vm.reversedCharges.collectAsState().value[tx.reversesKey])
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            tx.counterParty ?: when (tx.kind) {
                                "INCOME" -> "Incoming transfer"
                                TxKind.CONVERSION.name -> "Conversion"
                                else -> "Card payment"
                            },
                            style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f, fill = false),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        // The sender's name alone, e.g. to note it down for a customer.
                        if (tx.kind == "INCOME") Webhook.senderOf(tx.rawText)?.let { CopySenderButton(it) }
                    }
                    val sign = if (tx.kind == "EXPENSE") "−" else "+"
                    Text(
                        if (tx.kind == TxKind.CONVERSION.name) "${tx.amount} ${tx.currency} → ${tx.counterAmount} ${tx.counterCurrency}"
                        else "$sign${tx.amount} ${tx.currency}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                val date = tx.recordDateUtc?.let { Instant.parse(it).atZone(ZoneId.systemDefault()).format(dateFmt) }.orEmpty()
                Text(listOfNotNull(date, tx.accountLabel, sourceLabel(tx)).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                tx.note?.let { Text("Note: $it", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                Text(categoryLine(tx), style = MaterialTheme.typography.bodySmall)
                if (tx.webhookStatus != null) WebhookLine(tx)
            }
            if (tx.isFake) Text(
                "Fake · typed in by hand, not from TBC",
                color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.labelMedium,
            )
            tx.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                AssistChip(onClick = {}, label = { Text(statusLabel(tx.status)) })
                if (tx.rawText.isNotBlank()) CopyRawTextButton(tx.rawText)
                // Wraps on narrow phones, where Retry, Ignore and Rule… don't all fit beside the chip.
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    if (tx.status == TxStatus.FAILED) TextButton(onClick = { vm.retry(tx) }) { Text("Retry") }
                    if (tx.webhookStatus == Webhook.FAILED) TextButton(onClick = { vm.retryWebhook(tx) }) { Text("Send again") }
                    // After an app update, reads it again with the newer parser.
                    if (tx.status == TxStatus.UNPARSED) TextButton(onClick = { vm.reparse(tx) }) { Text("Retry") }
                    if (tx.status in setOf(TxStatus.FAILED, TxStatus.UNPARSED, TxStatus.NEEDS_ACCOUNT, TxStatus.PENDING, TxStatus.NO_MATCH))
                        TextButton(onClick = { vm.ignore(tx) }) { Text("Ignore") }
                    if (tx.counterParty != null && tx.kind != TxKind.REVERSAL.name) TextButton(onClick = { onMakeRule(tx) }) { Text("Rule…") }
                }
            }
        }
    }
}

/** What went to your webhook (the payment code, or the sender's name when there is none) and how it went. */
@Composable
private fun WebhookLine(tx: TransactionEntity) {
    val (text, color) = when (tx.webhookStatus) {
        Webhook.SENT -> "sent to webhook" to MaterialTheme.colorScheme.primary
        Webhook.FAILED -> "not accepted: ${tx.webhookError.orEmpty()}" to MaterialTheme.colorScheme.error
        else -> (tx.webhookError ?: "sending to webhook…") to MaterialTheme.colorScheme.onSurfaceVariant
    }
    val what = tx.webhookCode?.let { "Code $it" } ?: "By name: ${tx.webhookSender.orEmpty()}"
    Text("$what · $text", color = color, style = MaterialTheme.typography.bodySmall)
}

/** Copies just the sender's name of an incoming transfer. */
@Composable
private fun CopySenderButton(name: String) {
    val context = LocalContext.current
    IconButton(onClick = {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Sender", name))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU)
            Toast.makeText(context, "Name copied", Toast.LENGTH_SHORT).show()
    }, modifier = Modifier.size(32.dp)) {
        Icon(Icons.Default.ContentCopy, contentDescription = "Copy sender name", modifier = Modifier.size(16.dp))
    }
}

/** Copies the bank notification exactly as it arrived, e.g. to report a parsing problem. */
@Composable
private fun CopyRawTextButton(rawText: String) {
    val context = LocalContext.current
    IconButton(onClick = {
        // Flagged sensitive so Android 13+ doesn't preview the balance and card in its copy confirmation.
        val clip = ClipData.newPlainText("TBC notification", rawText).apply {
            description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        // Android 13+ shows its own confirmation when something is copied.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU)
            Toast.makeText(context, "Notification text copied", Toast.LENGTH_SHORT).show()
    }) {
        Icon(Icons.Default.ContentCopy, contentDescription = "Copy notification text", modifier = Modifier.size(20.dp))
    }
}

/** A reversal names the charge it cancelled; that charge itself has left the list. */
@Composable
private fun ReversalDetails(tx: TransactionEntity, charge: TransactionEntity?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            tx.counterParty ?: "Card payment", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text("↩ ${tx.amount} ${tx.currency}", style = MaterialTheme.typography.titleMedium)
    }
    Text("Reversal · ${localDate(tx.recordDateUtc)} · ${tx.accountLabel.orEmpty()}", style = MaterialTheme.typography.bodySmall)
    val which = charge?.let { "the ${localDate(it.recordDateUtc)} charge" } ?: "its charge"
    val inWallet = charge?.walletRecordId != null
    Text(
        when (tx.status) {
            TxStatus.REVERSING -> "Cancels $which" + if (inWallet) " · removing it from Wallet" else ""
            TxStatus.REVERSED -> "Cancelled $which" + if (inWallet) " · removed from Wallet and this list" else " · it never reached Wallet"
            TxStatus.FAILED -> "Cancels $which, which is still in Wallet"
            else -> "No ${tx.amount} ${tx.currency} charge on this card in the ${Reversals.WINDOW.toHours()} hours before, " +
                "so nothing was removed. If the cancelled charge is in the list, swipe it away."
        },
        style = MaterialTheme.typography.bodySmall,
    )
}

private fun localDate(utc: String?): String =
    utc?.let { Instant.parse(it).atZone(ZoneId.systemDefault()).format(dateFmt) }.orEmpty()

private fun categoryLine(tx: TransactionEntity): String = when (tx.categorySource) {
    null -> if (tx.kind == TxKind.CONVERSION.name) "Transfer from your ${tx.currency} account to your ${tx.counterCurrency} one"
        else "Category: decided when sent"
    "NONE" -> if (tx.kind == "INCOME") "Category: none · income is yours to file in Wallet"
        else "Category: none (Wallet files it as Unknown)"
    "USER_RULE" -> "Category: ${tx.categoryName} · your rule"
    "WALLET_RULE" -> "Category: ${tx.categoryName} · Wallet rule"
    "LEARNED" -> "Category: ${tx.categoryName} · learned from history"
    SyncWorker.TRANSFER_SOURCE -> when (tx.kind) {
        TxKind.CONVERSION.name -> "Transfer to ${tx.categoryName} · conversion"
        "EXPENSE" -> "Transfer to ${tx.categoryName} · your rule"
        else -> "Transfer from ${tx.categoryName} · your rule"
    }
    else -> "Category: ${tx.categoryName}"
}

private fun statusLabel(s: TxStatus) = when (s) {
    TxStatus.PENDING -> "Queued"
    TxStatus.NEEDS_ACCOUNT -> "Needs account"
    TxStatus.SENT -> "In Wallet"
    TxStatus.FAILED -> "Failed"
    TxStatus.UNPARSED -> "Unreadable"
    TxStatus.IGNORED -> "Ignored"
    TxStatus.DELETED -> "Deleted"
    TxStatus.REVERSING -> "Cancelling"
    TxStatus.REVERSED -> "Charge cancelled"
    TxStatus.NO_MATCH -> "No match"
}

/** A purchase dated now in Tbilisi time, so the simulated record lands in today's Wallet activity. */
private fun fakeSample(): String {
    val now = java.time.ZonedDateTime.now(su.iho.tbc2wallet.ingest.Ingest.BANK_ZONE)
    val stamp = now.format(DateTimeFormatter.ofPattern("dd/MM/yy HH:mm"))
    return "42.10 GEL\nTBC CARD VISA GOLD (***1234)\nShopsy $stamp\nBalance: 1500.00 GEL"
}

@Composable
private fun FakeNotificationDialog(onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Fake notification") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Paste or type the text of a TBC notification. It goes through the parser and rules " +
                        "like a real one, then goes to Wallet marked [fake] in the note and, when Wallet allows it, " +
                        "with the \"fake\" label.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    text, { text = it },
                    label = { Text("Notification text") },
                    placeholder = { Text(fakeSample(), fontFamily = FontFamily.Monospace) },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = { text = fakeSample() }) { Text("Use sample") }
            }
        },
        confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = { onSubmit(text) }) { Text("Simulate") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---------------------------------------------------------------- Rules

@Composable
private fun RulesScreen(vm: MainViewModel, onEdit: (UserRuleEntity) -> Unit) {
    val rules by vm.userRules.collectAsState()
    val walletRules by vm.walletRuleCount.collectAsState()
    val learned by vm.learned.collectAsState()
    var learnedOpen by rememberSaveable { mutableStateOf(false) }
    var forgetting by remember { mutableStateOf<LearnedEntity?>(null) }
    var deleting by remember { mutableStateOf<UserRuleEntity?>(null) }
    val clashes = remember(rules) { RuleClashes.find(rules.sortedBy { it.id }) { it.toUserRule() } }
    val clashing = remember(clashes) { clashes.flatMap { listOf(it.first.id, it.second.id) }.toSet() }
    // Extra bottom space so the + button never covers the last row.
    LazyColumn(
        contentPadding = PaddingValues(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("How a category is chosen", style = MaterialTheme.typography.titleSmall)
                    Text("1. Your rules below — always win")
                    Text("2. Wallet's own rules ($walletRules loaded)")
                    Text("3. Learned from your history (${learned.size} payees)")
                    Text("4. Otherwise none — Wallet marks it Unknown")
                    Text(
                        "History is re-read daily. If you fix a category in Wallet, that correction counts triple next time.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        if (rules.isEmpty()) item { EmptyState("No rules yet. Tap + or use \"Rule…\" on a transaction.") }
        else item { Text("Tap a rule to edit it.", style = MaterialTheme.typography.bodySmall) }
        items(clashes, key = { "clash-${it.first.id}-${it.second.id}" }) { clash ->
            ClashCard(clash, onKeep = { keep -> vm.deleteRule(if (keep == clash.first) clash.second else clash.first) }, onEdit = onEdit)
        }
        items(rules, key = { it.id }) { rule ->
            RuleRow(rule, clashing = rule.id in clashing, onEdit = { onEdit(rule) }, onDelete = { deleting = rule })
        }
        if (learned.isNotEmpty()) {
            item(key = "learned-header") {
                Row(
                    Modifier.fillMaxWidth().clickable { learnedOpen = !learnedOpen }.padding(top = 8.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Learned from your history (${learned.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Icon(
                        if (learnedOpen) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        if (learnedOpen) "Collapse" else "Expand",
                    )
                }
            }
            if (learnedOpen) {
                item(key = "learned-hint") {
                    Text(
                        "Rebuilt from Wallet every day. Tap one to turn it into your own rule, or swipe it away to forget it.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                items(learned, key = { "learned-" + it.payeeKey }) { entry ->
                    SwipeToDelete(onSwiped = { forgetting = entry }) {
                        LearnedRow(entry, onClick = {
                            onEdit(newRule(entry.payeeKey).copy(
                                matchType = "EXACT", categoryId = entry.categoryId, categoryName = entry.categoryName,
                            ))
                        })
                    }
                }
            }
        }
    }
    forgetting?.let { entry ->
        AlertDialog(
            onDismissRequest = { forgetting = null },
            title = { Text("Forget “${entry.payeeKey}”?") },
            text = { Text("It stops getting ${entry.categoryName} from your history, and later re-learns skip it. Your own rules aren't affected.") },
            confirmButton = {
                TextButton(onClick = { vm.forgetLearned(entry); forgetting = null }) { Text("Forget", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { forgetting = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { rule ->
        DeleteRuleDialog(rule, onConfirm = { vm.deleteRule(rule); deleting = null }, onDismiss = { deleting = null })
    }
}

@Composable
private fun DeleteRuleDialog(rule: UserRuleEntity, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete this rule?") },
        text = {
            Text("${ruleSummary(rule).replaceFirstChar { it.uppercase() }} → ${ruleTarget(rule)}.\n\nRecords already in Wallet stay as they are.")
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun RuleRow(rule: UserRuleEntity, clashing: Boolean, onEdit: () -> Unit, onDelete: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onEdit)) {
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                val how = if (rule.matchType == "EXACT") "is" else "contains"
                val scope = when (rule.appliesTo) { "EXPENSE" -> " · expenses"; "INCOME" -> " · income"; else -> "" }
                Text("Payee $how “${rule.pattern}”$scope", style = MaterialTheme.typography.bodyMedium)
                val labels = rule.labelNameList.joinToString("") { " · #$it" }
                Text("→ ${ruleTarget(rule)}$labels", style = MaterialTheme.typography.bodySmall)
            }
            if (clashing) Icon(Icons.Default.Warning, "Clashes with another rule", tint = MaterialTheme.colorScheme.error)
            IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, "Delete rule") }
        }
    }
}

private fun ruleSummary(rule: UserRuleEntity): String {
    val how = if (rule.matchType == "EXACT") "is" else "contains"
    val scope = when (rule.appliesTo) { "EXPENSE" -> " for expenses"; "INCOME" -> " for income"; else -> "" }
    return "payee $how “${rule.pattern}”$scope"
}

private fun ruleTarget(rule: UserRuleEntity) = rule.transferAccountName?.let { "Transfer with $it" } ?: rule.categoryName

private fun ruleOutcome(rule: UserRuleEntity) = ruleTarget(rule) + rule.labelNameList.joinToString("") { " #$it" }

/**
 * Short name for a rule on a clash button. Adds "exact" and the scope when set, and the category
 * and labels if that's still not enough, so the two buttons never read the same.
 */
private fun clashButtonName(rule: UserRuleEntity, other: UserRuleEntity): String {
    fun base(r: UserRuleEntity) = "“${r.pattern}”" + listOfNotNull(
        "exact".takeIf { r.matchType == "EXACT" },
        when (r.appliesTo) { "EXPENSE" -> "expenses"; "INCOME" -> "income"; else -> null },
    ).takeIf { it.isNotEmpty() }?.joinToString(prefix = " (", postfix = ")").orEmpty()
    val name = base(rule)
    return if (name.equals(base(other), ignoreCase = true)) "$name → ${ruleOutcome(rule)}" else name
}

/** Two rules that can match the same payee but disagree; only [RuleClash.winner] is applied. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClashCard(clash: RuleClash<UserRuleEntity>, onKeep: (UserRuleEntity) -> Unit, onEdit: (UserRuleEntity) -> Unit) {
    val (a, b) = clash.first to clash.second
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.Warning, null)
                Text("These rules clash", style = MaterialTheme.typography.titleSmall)
            }
            Text("• ${ruleSummary(a).replaceFirstChar { it.uppercase() }} → ${ruleOutcome(a)}", style = MaterialTheme.typography.bodySmall)
            Text("• ${ruleSummary(b).replaceFirstChar { it.uppercase() }} → ${ruleOutcome(b)}", style = MaterialTheme.typography.bodySmall)
            Text(
                "A payee matching both gets ${ruleOutcome(clash.winner)}, from the rule where ${ruleSummary(clash.winner)}.",
                style = MaterialTheme.typography.bodySmall,
            )
            for (rule in listOf(a, b)) {
                FlowRow {
                    TextButton(onClick = { onKeep(rule) }) { Text("Keep only ${clashButtonName(rule, other = if (rule == a) b else a)}") }
                    TextButton(onClick = { onEdit(rule) }) { Text("Edit") }
                }
            }
        }
    }
}

@Composable
private fun LearnedRow(entry: LearnedEntity, onClick: () -> Unit) {
    val used = entry.votes >= CategoryResolver.MIN_VOTES &&
        entry.votes.toDouble() / entry.totalVotes >= CategoryResolver.MIN_SHARE
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text("Payee is “${entry.payeeKey}”", style = MaterialTheme.typography.bodyMedium)
            Text(
                "→ ${entry.categoryName} · ${entry.votes} of ${entry.totalVotes} votes" + if (used) "" else " · not used yet",
                style = MaterialTheme.typography.bodySmall,
                color = if (used) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RuleDialog(vm: MainViewModel, initial: UserRuleEntity, source: TransactionEntity?, onDismiss: () -> Unit) {
    val categories by vm.categories.collectAsState()
    val frequent by vm.frequentCategories.collectAsState()
    val labels by vm.labels.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val rules by vm.userRules.collectAsState()
    // A prefilled transfer account (id + name) is kept even if it's no longer in the loaded list.
    var transferAccount by remember {
        mutableStateOf(initial.transferAccountId?.let { it to (initial.transferAccountName ?: it) })
    }
    var asTransfer by remember { mutableStateOf(initial.transferAccountId != null) }
    // label id -> name; starts from the rule so its labels survive even if Wallet's list isn't loaded.
    var chosenLabels by remember { mutableStateOf(initial.labelIdList.zip(initial.labelNameList).toMap()) }
    val editing = initial.id != 0L
    var pattern by remember { mutableStateOf(initial.pattern) }
    var matchType by remember { mutableStateOf(initial.matchType) }
    var appliesTo by remember { mutableStateOf(initial.appliesTo) }
    var picking by remember { mutableStateOf(false) }
    var confirmingDelete by remember { mutableStateOf(false) }
    // A prefilled category (id + name) is kept even if it's no longer in the loaded list.
    var selected by remember {
        mutableStateOf(initial.categoryId.takeIf { it.isNotEmpty() }?.let { CategoryEntity(it, initial.categoryName, null) })
    }
    // The live catalog entry when there is one, so the field and the saved name use its current name and group.
    val picked = selected?.let { s -> categories.firstOrNull { it.id == s.id } ?: s }
    val pickerRows = remember(categories) { CategoryTree.rowsById(CategoryTree.build(categories)) }

    // The rule as it would be saved; null until it has a category or transfer account.
    fun draft(): UserRuleEntity? {
        val transfer = transferAccount.takeIf { asTransfer }
        val category = picked.takeIf { transfer == null }
        if (transfer == null && category == null) return null
        return initial.copy(
            pattern = pattern, matchType = matchType, appliesTo = appliesTo,
            categoryId = category?.id ?: "",
            categoryName = category?.displayName ?: "",
            transferAccountId = transfer?.first,
            // Current "Name (CUR)" from Wallet, so rules saved before the currency was added pick it up.
            transferAccountName = transfer?.let { (id, name) -> accounts.firstOrNull { it.id == id }?.let(::accountLabel) ?: name },
            labelIds = chosenLabels.keys.joinToString("\n"),
            // Prefer Wallet's current name in case a label was renamed since the rule was saved.
            labelNames = chosenLabels.map { (id, name) -> labels.firstOrNull { it.id == id }?.name ?: name }.joinToString("\n"),
        )
    }
    // Another rule that this one would exactly repeat; saving is blocked while there is one.
    val duplicate = draft()?.takeIf { it.pattern.isNotBlank() }?.toUserRule()?.let { d ->
        rules.firstOrNull { it.id != initial.id && RuleClashes.sameRule(it.toUserRule(), d) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (editing) "Edit rule" else "New rule") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(pattern, { pattern = it }, label = { Text("Payee text") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(matchType == "CONTAINS", { matchType = "CONTAINS" }, label = { Text("Contains") })
                    FilterChip(matchType == "EXACT", { matchType = "EXACT" }, label = { Text("Exact") })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("ANY" to "Any", "EXPENSE" to "Expenses", "INCOME" to "Income").forEach { (v, l) ->
                        FilterChip(appliesTo == v, { appliesTo = v }, label = { Text(l) })
                    }
                }
                Text("Record as", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(!asTransfer, { asTransfer = false }, label = { Text("Category") })
                    FilterChip(asTransfer, { asTransfer = true }, label = { Text("Transfer") })
                }
                // Labels on the rule that Wallet no longer lists still show, so they can be removed.
                val shown = labels.map { it.id to it.name } + chosenLabels.filterKeys { id -> labels.none { it.id == id } }.toList()
                LabelPicker(shown, chosenLabels) { id, name ->
                    chosenLabels = if (id in chosenLabels) chosenLabels - id else chosenLabels + (id to name)
                }
                if (asTransfer) {
                    // Wallet creates the other side of the transfer there, which it won't do in a bank-synced account.
                    TransferAccountPicker(accounts.filterNot { it.isBankSync }, transferAccount) { transferAccount = it }
                    Text(
                        "An expense becomes a transfer to this account, income a transfer from it.",
                        style = MaterialTheme.typography.bodySmall,
                        // As wide as the field above; a long line would otherwise widen the whole dialog.
                        modifier = Modifier.widthIn(max = OutlinedTextFieldDefaults.MinWidth),
                    )
                } else if (categories.isEmpty() && selected == null) {
                    Text("No categories loaded. Add your token in Settings and tap Refresh.", color = MaterialTheme.colorScheme.error)
                } else {
                    // Wallet-style picker on its own screen; the field shows the pick with its badge.
                    // A plain click target over the read-only field, so TalkBack announces it as a button.
                    Box {
                    OutlinedTextField(
                        value = picked?.displayName ?: "",
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Category") }, singleLine = true,
                        placeholder = { Text("Choose…") },
                        // The picker's own row for it, so the badge keeps the group color it had there.
                        leadingIcon = picked?.let { c ->
                            { val row = pickerRows[c.id]?.first
                              CategoryIcon(row?.iconKey ?: c.systemId ?: c.groupId ?: c.name, row?.color ?: c.color, 28.dp) }
                        },
                        trailingIcon = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Box(Modifier.matchParentSize().padding(top = 8.dp).clickable(onClickLabel = "Choose category", role = Role.Button) { picking = true })
                    }
                    if (picking) CategoryPickerDialog(categories, onPick = { selected = it; picking = false }, onDismiss = { picking = false }, frequent = frequent)
                }
                if (duplicate != null) Text(
                    "You already have this rule, so it can't be saved again.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.widthIn(max = OutlinedTextFieldDefaults.MinWidth),
                )
                // Only when the record would make the list: a category rule that matches it, on a record that isn't a transfer.
                val listsSource = source?.walletRecordId != null && !asTransfer &&
                    source.categorySource != SyncWorker.TRANSFER_SOURCE && source.kind != null && pattern.isNotBlank() &&
                    UserRule(pattern, MatchType.valueOf(matchType), AppliesTo.valueOf(appliesTo), "", "")
                        .matches(TxKind.valueOf(source.kind), source.counterParty.orEmpty())
                if (listsSource) Text(
                    "After saving, you can pick which records in Wallet to update, this one included.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.widthIn(max = OutlinedTextFieldDefaults.MinWidth),
                )
                // Wallet's API can't turn an existing record into a transfer, so only category rules update older ones.
                // It applies the rule as saved, so it waits until unsaved edits are saved or undone.
                val unsaved = pattern != initial.pattern || matchType != initial.matchType || appliesTo != initial.appliesTo ||
                    asTransfer || picked?.id != initial.categoryId || chosenLabels.keys.toList() != initial.labelIdList
                if (editing && initial.transferAccountId == null) TextButton(
                    onClick = { vm.findOlderRecords(initial.id); onDismiss() },
                    enabled = !unsaved,
                    contentPadding = PaddingValues(0.dp),
                ) { Text("Apply to older records…") }
            }
        },
        confirmButton = {
            TextButton(
                enabled = pattern.isNotBlank() && (if (asTransfer) transferAccount != null else selected != null) && duplicate == null,
                onClick = {
                    vm.saveRule(draft()!!, fromTx = source)
                    onDismiss()
                },
            ) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (editing) TextButton(onClick = { confirmingDelete = true }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
    if (confirmingDelete) DeleteRuleDialog(
        initial,
        onConfirm = { vm.deleteRule(initial); confirmingDelete = false; onDismiss() },
        onDismiss = { confirmingDelete = false },
    )
}

// ---------------------------------------------------------------- Settings

@Composable
private fun SettingsScreen(vm: MainViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val accounts by vm.accounts.collectAsState()
    val version by vm.settingsVersion.collectAsState()
    var hasAccess by remember { mutableStateOf(vm.hasNotificationAccess()) }
    var canAlert by remember { mutableStateOf(canPostNotifications(context)) }
    var canSms by remember { mutableStateOf(canReadSms(context)) }
    LifecycleResumeEffect(Unit) {
        hasAccess = vm.hasNotificationAccess()
        canAlert = canPostNotifications(context)
        canSms = canReadSms(context)
        onPauseOrDispose {}
    }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { canAlert = it }
    val smsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { canSms = it }
    // Steps are numbered from 1 whichever ones are shown; the access step disappears once everything is granted.
    val showAccess = !hasAccess || !canAlert || !canSms
    val step = if (showAccess) 1 else 0

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (showAccess) Section("1. Access") {
            if (!hasAccess) {
                Text("Needed to read TBC notifications.")
                Button(onClick = { context.startActivity(Intent(ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) {
                    Text("Open notification access")
                }
            }
            if (!canAlert) OutlinedButton(onClick = { notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                Text("Allow alerts when something needs attention")
            }
            if (!canSms) {
                OutlinedButton(onClick = { smsPermission.launch(Manifest.permission.RECEIVE_SMS) }) {
                    Text("Allow reading SMS from TBC")
                }
                Text(
                    "For when TBC sends SMS instead of push notifications. Only SMS from the senders in Advanced " +
                        "(“TBC SMS”) are read; a transaction that comes both ways is recorded once.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        Section("${step + 1}. Wallet API token") {
            var token by remember { mutableStateOf("") }
            Text(
                if (vm.settings.hasToken) "Token saved (encrypted on this phone)." else
                    "Create one in Wallet web (Premium plan), then paste it here.",
                style = MaterialTheme.typography.bodySmall,
            )
            val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
            TextButton(
                onClick = { uriHandler.openUri("https://web.budgetbakers.com/settings/rest-api/create-token") },
                contentPadding = PaddingValues(0.dp),
            ) { Text("Get a token on Wallet web") }
            OutlinedTextField(
                value = token, onValueChange = { token = it },
                label = { Text(if (vm.settings.hasToken) "Replace token" else "Paste token") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = token.isNotBlank(), onClick = { vm.saveToken(token); token = "" }) { Text("Save & connect") }
                OutlinedButton(enabled = vm.settings.hasToken, onClick = { vm.refreshFromWallet(learn = true) }) { Text("Refresh from Wallet") }
            }
        }

        Section("${step + 2}. Where each currency goes") {
            key(version) {
                val currencies = vm.settings.seenCurrencies.sorted()
                if (accounts.isEmpty()) Text("Connect your token to load accounts.", style = MaterialTheme.typography.bodySmall)
                else currencies.forEach { cur ->
                    AccountPicker(cur, accounts.filter { it.currency == cur || it.currency.isBlank() }, vm.settings.accountFor(cur)) {
                        vm.setAccount(cur, it)
                    }
                }
                val synced = accounts.filter { it.isBankSync && it.id in currencies.mapNotNull(vm.settings::accountFor) }
                if (synced.isNotEmpty()) Text(
                    "“${synced.joinToString { it.name }}” is bank-synced — transactions would be duplicated there. Use a manual account.",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                )
                Text("New currencies appear here after the first notification in that currency.", style = MaterialTheme.typography.bodySmall)
            }
        }

        Section("Payment webhook") {
            key(version) {
                var url by remember { mutableStateOf(vm.settings.webhookUrl) }
                var regex by remember { mutableStateOf(vm.settings.webhookRegex) }
                var sample by remember { mutableStateOf("") }
                Text(
                    "When incoming money has a description in which the regex finds a code, the code is POSTed to this " +
                        "address as JSON (code, sender, amount, currency, description, date, id). Once per payment, even when it " +
                        "comes both as a push and as an SMS. An empty URL turns it off; an empty regex turns off sends by code.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    url, { url = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Webhook URL") },
                    placeholder = { Text("https://example.com/payments/confirm") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    isError = url.isNotBlank() && Webhook.validUrl(url) == null,
                    supportingText = { if (url.isNotBlank() && Webhook.validUrl(url) == null) Text("Must be an https:// address") },
                )
                var auth by remember { mutableStateOf("") }
                val hasAuth = vm.settings.hasWebhookAuth
                OutlinedTextField(
                    auth, { auth = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text(if (hasAuth) "Replace Authorization header" else "Authorization header") },
                    placeholder = { Text("Bearer …") },
                    visualTransformation = PasswordVisualTransformation(),
                    isError = !Webhook.validHeaderValue(auth),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    supportingText = {
                        Text(if (hasAuth) "Saved (encrypted on this phone). Leave empty to keep it; “Send test request” shows what is sent."
                            else "The whole header value, e.g. “Bearer abc123” (any case of “bearer” is sent as “Bearer”). Optional.")
                    },
                )
                if (hasAuth) TextButton(onClick = { vm.setWebhook(url, regex, auth = "") }, contentPadding = PaddingValues(0.dp)) {
                    Text("Remove Authorization header")
                }
                val compiled = Webhook.compile(regex)
                OutlinedTextField(
                    regex, { regex = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Code regex") },
                    placeholder = { Text("^([A-Z0-9]{6})$") },
                    isError = regex.isNotBlank() && compiled == null,
                    supportingText = {
                        Text(if (regex.isNotBlank() && compiled == null) "Not a valid regular expression"
                            else "Sends the first (…) group if there is one, else the whole match. Case-sensitive; start with (?i) to ignore case.")
                    },
                )
                OutlinedTextField(
                    sample, { sample = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Try a description") },
                    supportingText = {
                        Text(when {
                            sample.isBlank() -> "Type a description to see what would be sent."
                            compiled == null -> "Enter a regex first."
                            else -> Webhook.extract(compiled, sample)?.let { "Would send code: $it" } ?: "No code found, nothing would be sent."
                        })
                    },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { if (vm.setWebhook(url, regex, auth.ifBlank { null })) auth = "" }) { Text("Save webhook") }
                    OutlinedButton(onClick = { vm.testWebhook(url, auth) }) { Text("Send test request") }
                }
                vm.webhookTest.collectAsState().value?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Send transfers without a code by sender name")
                        Text(
                            "A TBC-to-TBC transfer has no description, only the sender's name. It goes with \"code\": null " +
                                "and \"sender\", once its SMS arrives.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(checked = vm.settings.webhookByName, onCheckedChange = vm::setWebhookByName)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Hide SMS notifications with a code")
                        Text(
                            "Removes the SMS app's notification for a TBC SMS whose code goes to the webhook. " +
                                "The SMS stays in the SMS app; other TBC SMS still notify.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(checked = vm.settings.hideCodeSms, onCheckedChange = vm::setHideCodeSms)
                }
            }
        }

        Section("Advanced") {
            key(version) {
                var pkg by remember { mutableStateOf(vm.settings.tbcPackage) }
                OutlinedTextField(
                    pkg, { pkg = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("TBC app package") },
                    supportingText = { Text("Leave blank to detect it from the first TBC notification.") },
                )
                OutlinedButton(onClick = { vm.setTbcPackage(pkg) }) { Text("Save package") }
            }
            key(version) {
                var senders by remember { mutableStateOf(vm.settings.smsSenders.joinToString(", ")) }
                OutlinedTextField(
                    senders, { senders = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("TBC SMS senders") },
                    supportingText = { Text("SMS from these senders are read as TBC, comma-separated. Empty turns SMS reading off.") },
                )
                OutlinedButton(onClick = { vm.setSmsSenders(senders) }) { Text("Save senders") }
            }
            key(version) { Text("Last sync: ${vm.settings.lastSyncMessage ?: "never"}", style = MaterialTheme.typography.bodySmall) }
            OutlinedButton(onClick = { vm.syncNow() }) { Text("Sync now") }
        }

        Text(
            "Version ${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_SHA})",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Says how a transaction came in, but only once SMS are in play: push alone is the usual case. */
private fun sourceLabel(tx: TransactionEntity): String? = when {
    tx.alsoVia != null -> "push + SMS"
    tx.source == TxSource.SMS -> "SMS"
    else -> null
}

private fun canReadSms(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

private fun canPostNotifications(context: Context): Boolean =
    Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountPicker(currency: String, options: List<AccountEntity>, selectedId: String?, onSelect: (String?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val selected = options.firstOrNull { it.id == selectedId }
    ExposedDropdownMenuBox(expanded, { expanded = it }) {
        OutlinedTextField(
            value = selected?.name ?: "Not set", onValueChange = {}, readOnly = true,
            label = { Text(currency) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded, { expanded = false }) {
            if (options.isEmpty()) DropdownMenuItem(text = { Text("No $currency accounts in Wallet") }, onClick = { expanded = false })
            options.forEach { acc ->
                DropdownMenuItem(
                    text = { Text(acc.name + if (acc.isBankSync) "  (bank-synced)" else "") },
                    onClick = { onSelect(acc.id); expanded = false },
                )
            }
            if (selected != null) DropdownMenuItem(text = { Text("Clear") }, onClick = { onSelect(null); expanded = false })
        }
    }
}

/** Multi-select drop-down of Wallet labels. [options] and [chosen] are id -> name; the menu stays open while ticking. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LabelPicker(options: List<Pair<String, String>>, chosen: Map<String, String>, onToggle: (String, String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded, { expanded = it }) {
        OutlinedTextField(
            value = if (chosen.isEmpty()) "None" else options.filter { it.first in chosen }.joinToString(", ") { it.second },
            // One line, so many or long labels can't stretch the dialog past its buttons.
            onValueChange = {}, readOnly = true, singleLine = true,
            label = { Text("Labels") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(expanded, { expanded = false }) {
            if (options.isEmpty()) DropdownMenuItem(
                text = { Text("No labels loaded. Add your token in Settings and tap Refresh.") },
                onClick = { expanded = false },
            )
            options.forEach { (id, name) ->
                DropdownMenuItem(
                    text = { Text(name) },
                    leadingIcon = { Checkbox(checked = id in chosen, onCheckedChange = null) },
                    onClick = { onToggle(id, name) },
                )
            }
        }
    }
}

/** A Wallet account for the other side of a transfer. [selected] is (id, name). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TransferAccountPicker(
    options: List<AccountEntity>, selected: Pair<String, String>?, onSelect: (Pair<String, String>) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded, { expanded = it }) {
        OutlinedTextField(
            value = selected?.second ?: "Choose account", onValueChange = {}, readOnly = true,
            label = { Text("Other account") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            // Default text field width, like the dialog's other fields, so switching modes doesn't resize it.
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(expanded, { expanded = false }) {
            if (options.isEmpty()) DropdownMenuItem(
                text = { Text("No manual accounts loaded. Add your token in Settings and tap Refresh.") },
                onClick = { expanded = false },
            )
            options.forEach { acc ->
                DropdownMenuItem(
                    text = { Text(accountLabel(acc)) },
                    onClick = { onSelect(acc.id to accountLabel(acc)); expanded = false },
                )
            }
        }
    }
}

/** Name with currency, so two accounts with the same name ("Cash") stay distinguishable. */
private fun accountLabel(acc: AccountEntity) = "${acc.name} (${acc.currency})"

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        content()
    }
}

@Composable
private fun EmptyState(text: String) {
    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
