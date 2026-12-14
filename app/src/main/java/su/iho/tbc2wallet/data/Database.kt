package su.iho.tbc2wallet.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import su.iho.tbc2wallet.categorize.AppliesTo
import su.iho.tbc2wallet.categorize.MatchType
import su.iho.tbc2wallet.categorize.RuleClashes
import su.iho.tbc2wallet.categorize.UserRule

enum class TxStatus {
    PENDING,        // parsed, waiting to be sent
    NEEDS_ACCOUNT,  // no Wallet account mapped for this currency yet
    SENT,           // created in Wallet
    FAILED,         // Wallet rejected it (bad input); needs a look
    UNPARSED,       // TBC notification in a format the parser doesn't know
    IGNORED,        // dismissed by you
    DELETED,        // swiped off the list by you, or cancelled by a reversal; the row stays so a re-posted notification isn't sent again
    // Reversal notifications only:
    REVERSING,      // matched to a charge; that charge is being removed from Wallet
    REVERSED,       // the charge it cancels is gone from Wallet and from the list
    NO_MATCH,       // no recent charge with the same amount and card; left for you to handle
}

@Entity(tableName = "transactions")
data class TransactionEntity(
    @PrimaryKey val dedupKey: String,
    val kind: String?,              // a TxKind name, null when unparsed
    val amount: String?,            // positive decimal as text
    val currency: String?,
    val counterParty: String?,
    val accountLabel: String?,
    val cardLast4: String?,
    val recordDateUtc: String?,     // ISO-8601 instant sent to Wallet
    val rawText: String,
    val status: TxStatus,
    val walletRecordId: String? = null,
    val categoryId: String? = null,
    val categoryName: String? = null,
    val categorySource: String? = null,
    val error: String? = null,
    val receivedAt: Long,
    @ColumnInfo(defaultValue = "0") val isFake: Boolean = false,    // typed in by hand from the Activity tab to test parsing and rules
    val reversesKey: String? = null,    // a reversal's link to the charge it cancels
    @ColumnInfo(defaultValue = "0") val countedInUsage: Boolean = false,    // its Wallet record is already in category_usage
    val counterAmount: String? = null,      // conversions: what arrived in counterCurrency, while amount/currency left
    val counterCurrency: String? = null,
    @ColumnInfo(defaultValue = "PUSH") val source: String = TxSource.PUSH,    // how it arrived: TBC push or TBC SMS
    val note: String? = null,       // TBC's own description (SMS "Description:"), sent as the Wallet note
    val alsoVia: String? = null,    // the same transaction came in again by the other source and was dropped as a duplicate
    val sentNote: String? = null,   // the note as last written to Wallet; differs from note = still to patch there
    val webhookCode: String? = null,    // payment code found in the note by your regex, posted to your webhook; null for a send by sender name
    val webhookStatus: String? = null,  // a Webhook status; null = nothing to post
    val webhookError: String? = null,
    val webhookSender: String? = null,  // the sender's name as posted (TBC-to-TBC "Deposit Money"), null when unknown
)

object TxSource {
    const val PUSH = "PUSH"
    const val SMS = "SMS"
}

@Entity(tableName = "user_rules")
data class UserRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val pattern: String,
    val matchType: String,   // CONTAINS / EXACT
    val appliesTo: String,   // ANY / EXPENSE / INCOME
    val categoryId: String,
    val categoryName: String,
    val labelIds: String = "",     // Wallet label ids, joined with \n
    val labelNames: String = "",   // their names at the time, same order
    // Set = record matches as a transfer to (expense) / from (income) this Wallet account, not a category.
    val transferAccountId: String? = null,
    val transferAccountName: String? = null,
)

val UserRuleEntity.labelIdList: List<String> get() = labelIds.split("\n").filter { it.isNotBlank() }
val UserRuleEntity.labelNameList: List<String> get() = labelNames.split("\n").filter { it.isNotBlank() }

fun UserRuleEntity.toUserRule() =
    UserRule(pattern, MatchType.valueOf(matchType), AppliesTo.valueOf(appliesTo), categoryId, categoryName, labelIdList,
        transferAccountId, transferAccountName)

@Entity(tableName = "wallet_rules")
data class WalletRuleEntity(
    @PrimaryKey val id: String,
    val keywords: String,    // joined with \n
    val categoryId: String,
    val categoryName: String,
    val fromAccountId: String?,
)

/** How many of your Wallet records (last 12 months) sit in each category, as of the last history read. */
@Entity(tableName = "category_usage")
data class CategoryUsageEntity(
    @PrimaryKey val categoryId: String,
    val uses: Int,
)

@Entity(tableName = "learned")
data class LearnedEntity(
    @PrimaryKey val payeeKey: String,
    val categoryId: String,
    val categoryName: String,
    val votes: Int,
    val totalVotes: Int,
)

@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey val id: String,
    val name: String,
    val parentName: String?,
    val parentId: String? = null,
    val groupId: String? = null,
    val groupName: String? = null,
    /** Hex as Wallet sends it, e.g. "#26c6da". */
    val color: String? = null,
    val systemId: String? = null,
)

/**
 * How the category reads outside the picker: "Bar, cafe › Tea" for a custom subcategory,
 * "Food & Drinks › Groceries" for a category inside a Wallet group, and just the name for
 * a group's own category or one with no group.
 */
val CategoryEntity.displayName: String
    get() = when {
        !parentName.isNullOrBlank() -> "$parentName › $name"
        !groupName.isNullOrBlank() && systemId != groupId && !groupName.equals(name, ignoreCase = true) -> "$groupName › $name"
        else -> name
    }

@Entity(tableName = "labels")
data class LabelEntity(
    @PrimaryKey val id: String,
    val name: String,
)

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey val id: String,
    val name: String,
    val currency: String,
    val isBankSync: Boolean,
)

@Dao
abstract class AppDao {
    // --- transactions
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertIfNew(tx: TransactionEntity): Long   // -1 when it already existed

    @Query("SELECT * FROM transactions WHERE status != 'DELETED' ORDER BY receivedAt DESC LIMIT 300")
    abstract fun observeTransactions(): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions WHERE status IN ('PENDING','NEEDS_ACCOUNT') ORDER BY receivedAt")
    abstract suspend fun toSend(): List<TransactionEntity>

    @Query("SELECT dedupKey, walletRecordId, categoryId FROM transactions WHERE walletRecordId IS NOT NULL")
    abstract suspend fun sentAssignments(): List<SentAssignment>

    @Query("SELECT walletRecordId FROM transactions WHERE isFake = 1 AND walletRecordId IS NOT NULL")
    abstract suspend fun fakeWalletRecordIds(): List<String>

    @Query("SELECT * FROM transactions WHERE status = 'REVERSING' ORDER BY receivedAt")
    abstract suspend fun toReverse(): List<TransactionEntity>

    /** Charges a reversal could cancel: not yet cancelled, deleted or ignored. */
    @Query("""SELECT * FROM transactions WHERE kind = 'EXPENSE' AND currency = :currency AND isFake = :fake
        AND status IN ('PENDING','NEEDS_ACCOUNT','FAILED','SENT')
        AND dedupKey NOT IN (SELECT reversesKey FROM transactions WHERE reversesKey IS NOT NULL)""")
    abstract suspend fun reversalCandidates(currency: String, fake: Boolean): List<TransactionEntity>

    /** The charges reversals cancelled, so a reversal's card can say which one. */
    @Query("SELECT * FROM transactions WHERE dedupKey IN (SELECT reversesKey FROM transactions WHERE reversesKey IS NOT NULL)")
    abstract fun observeReversedCharges(): Flow<List<TransactionEntity>>

    /** Real transactions from [otherSource] that arrived around [since]..[until] and haven't been paired with a twin yet. */
    @Query("""SELECT * FROM transactions WHERE isFake = 0 AND source = :otherSource AND alsoVia IS NULL
        AND kind IS NOT NULL AND receivedAt BETWEEN :since AND :until""")
    abstract suspend fun twinCandidates(otherSource: String, since: Long, until: Long): List<TransactionEntity>

    @Query("UPDATE transactions SET alsoVia = :via WHERE dedupKey = :key")
    abstract suspend fun setAlsoVia(key: String, via: String)

    @Query("SELECT * FROM transactions WHERE dedupKey = :key")
    abstract suspend fun tx(key: String): TransactionEntity?

    @Upsert protected abstract suspend fun upsertRaw(tx: TransactionEntity)

    @Query("SELECT status FROM transactions WHERE dedupKey = :key")
    abstract suspend fun statusOf(key: String): TxStatus?

    @Query("SELECT alsoVia FROM transactions WHERE dedupKey = :key")
    abstract suspend fun alsoViaOf(key: String): String?

    @Query("SELECT note FROM transactions WHERE dedupKey = :key")
    abstract suspend fun noteOf(key: String): String?

    /** Gives a transaction the description its twin brought (the SMS of an incoming push), unless it has one. */
    @Query("UPDATE transactions SET note = :note WHERE dedupKey = :key AND note IS NULL")
    abstract suspend fun setNoteIfMissing(key: String, note: String)

    @Query("SELECT webhookCode, webhookStatus, webhookError, webhookSender FROM transactions WHERE dedupKey = :key AND webhookStatus IS NOT NULL")
    abstract suspend fun webhookOf(key: String): WebhookState?

    /** Queues a webhook send unless this transaction already has one (posted or not): one per bank operation. */
    @Query("""UPDATE transactions SET webhookCode = :code, webhookSender = :sender, webhookStatus = 'PENDING', webhookError = NULL
        WHERE dedupKey = :key AND webhookStatus IS NULL""")
    abstract suspend fun setWebhookIfMissing(key: String, code: String?, sender: String?): Int

    @Query("SELECT * FROM transactions WHERE webhookStatus = 'PENDING' ORDER BY receivedAt")
    abstract suspend fun webhooksToSend(): List<TransactionEntity>

    @Query("UPDATE transactions SET webhookStatus = :status, webhookError = :error WHERE dedupKey = :key")
    abstract suspend fun setWebhookResult(key: String, status: String, error: String?)

    @Query("UPDATE transactions SET sentNote = :note WHERE dedupKey = :key")
    abstract suspend fun setSentNote(key: String, note: String?)

    /** In Wallet, but their note changed after they were sent (the SMS twin came later). */
    @Query("""SELECT * FROM transactions WHERE status = 'SENT' AND walletRecordId IS NOT NULL AND note IS NOT NULL
        AND (sentNote IS NULL OR sentNote != note)""")
    abstract suspend fun notesToPatch(): List<TransactionEntity>

    /**
     * Saves [tx], but a row you deleted while it was being sent stays deleted, and a twin that
     * arrived by the other source meanwhile stays paired and keeps the note it brought.
     */
    @Transaction open suspend fun upsertTx(tx: TransactionEntity) {
        val hook = webhookOf(tx.dedupKey)
        val kept = tx.copy(alsoVia = alsoViaOf(tx.dedupKey) ?: tx.alsoVia, note = noteOf(tx.dedupKey) ?: tx.note)
            // The webhook worker owns these; a copy read before it posted mustn't put the code back in the queue.
            .let { if (hook != null) it.copy(webhookCode = hook.webhookCode, webhookStatus = hook.webhookStatus,
                webhookError = hook.webhookError, webhookSender = hook.webhookSender) else it }
        upsertRaw(if (statusOf(tx.dedupKey) == TxStatus.DELETED) kept.copy(status = TxStatus.DELETED) else kept)
    }

    @Query("UPDATE transactions SET status = :status, error = NULL WHERE dedupKey = :key")
    abstract suspend fun setStatus(key: String, status: TxStatus)

    /** Mirrors a category set in Wallet by your rule onto the app's own copies of those records. */
    @Query("UPDATE transactions SET categoryId = :categoryId, categoryName = :categoryName, categorySource = 'USER_RULE' WHERE walletRecordId IN (:recordIds)")
    abstract suspend fun setRuleCategory(recordIds: List<String>, categoryId: String, categoryName: String)

    @Query("UPDATE transactions SET status = 'PENDING', error = NULL WHERE status = 'NEEDS_ACCOUNT'")
    abstract suspend fun requeueNeedsAccount()

    // --- rules & caches
    @Query("SELECT * FROM user_rules ORDER BY id DESC") abstract fun observeUserRules(): Flow<List<UserRuleEntity>>
    @Query("SELECT * FROM user_rules ORDER BY id") abstract suspend fun userRules(): List<UserRuleEntity>
    @Insert abstract suspend fun insertUserRule(rule: UserRuleEntity): Long
    @Update abstract suspend fun updateUserRule(rule: UserRuleEntity)
    @Query("DELETE FROM user_rules WHERE id = :id") abstract suspend fun deleteUserRule(id: Long)
    /** Deletes later copies of the same rule, keeping the oldest; in one transaction so no edit lands in between. */
    @Transaction open suspend fun removeDuplicateRules() =
        RuleClashes.duplicates(userRules()) { it.toUserRule() }.forEach { deleteUserRule(it.id) }

    @Query("SELECT * FROM wallet_rules") abstract suspend fun walletRules(): List<WalletRuleEntity>
    @Query("SELECT COUNT(*) FROM wallet_rules") abstract fun observeWalletRuleCount(): Flow<Int>
    @Query("DELETE FROM wallet_rules") abstract suspend fun clearWalletRules()
    @Insert abstract suspend fun insertWalletRules(rules: List<WalletRuleEntity>)
    @Transaction open suspend fun replaceWalletRules(rules: List<WalletRuleEntity>) { clearWalletRules(); insertWalletRules(rules) }

    @Query("SELECT * FROM learned") abstract suspend fun learned(): List<LearnedEntity>
    @Query("SELECT * FROM learned ORDER BY payeeKey") abstract fun observeLearned(): Flow<List<LearnedEntity>>
    @Query("SELECT COUNT(*) FROM learned") abstract fun observeLearnedCount(): Flow<Int>
    @Query("DELETE FROM learned WHERE payeeKey = :payeeKey") abstract suspend fun deleteLearned(payeeKey: String)
    @Query("DELETE FROM learned") abstract suspend fun clearLearned()
    @Insert abstract suspend fun insertLearned(items: List<LearnedEntity>)
    @Transaction open suspend fun replaceLearned(items: List<LearnedEntity>) { clearLearned(); insertLearned(items) }

    @Query("DELETE FROM category_usage") abstract suspend fun clearCategoryUsage()
    @Insert abstract suspend fun insertCategoryUsage(items: List<CategoryUsageEntity>)
    @Query("UPDATE transactions SET countedInUsage = 0") abstract suspend fun clearCountedInUsage()
    @Query("UPDATE transactions SET countedInUsage = 1 WHERE walletRecordId IN (:recordIds)")
    abstract suspend fun markCountedInUsage(recordIds: List<String>)

    /** New usage counts, and which of this app's records they already include (so they aren't counted twice). */
    @Transaction open suspend fun replaceCategoryUsage(items: List<CategoryUsageEntity>, countedRecordIds: List<String>) {
        clearCategoryUsage()
        insertCategoryUsage(items)
        clearCountedInUsage()
        countedRecordIds.chunked(500).forEach { markCountedInUsage(it) }  // under SQLite's bound-variable limit
    }

    @Query("SELECT * FROM categories ORDER BY parentName, name") abstract fun observeCategories(): Flow<List<CategoryEntity>>
    /**
     * Category ids by how often you use them, most used first: your Wallet history as last counted,
     * plus the records this app has sent that weren't in it. All of them; the caller drops stale ids first.
     */
    @Query("""SELECT categoryId FROM (
            SELECT categoryId, uses FROM category_usage
            UNION ALL
            SELECT categoryId, 1 AS uses FROM transactions
            WHERE categoryId IS NOT NULL AND isFake = 0 AND status != 'DELETED' AND walletRecordId IS NOT NULL
                AND (categorySource IS NULL OR categorySource != 'TRANSFER')
                AND countedInUsage = 0
        ) GROUP BY categoryId ORDER BY SUM(uses) DESC, categoryId""")
    abstract fun observeFrequentCategoryIds(): Flow<List<String>>
    @Query("DELETE FROM categories") abstract suspend fun clearCategories()
    @Insert abstract suspend fun insertCategories(items: List<CategoryEntity>)
    @Transaction open suspend fun replaceCategories(items: List<CategoryEntity>) { clearCategories(); insertCategories(items) }

    @Query("SELECT * FROM labels ORDER BY name") abstract fun observeLabels(): Flow<List<LabelEntity>>
    @Query("DELETE FROM labels") abstract suspend fun clearLabels()
    @Insert abstract suspend fun insertLabels(items: List<LabelEntity>)
    @Transaction open suspend fun replaceLabels(items: List<LabelEntity>) { clearLabels(); insertLabels(items) }

    @Query("SELECT * FROM accounts") abstract suspend fun accounts(): List<AccountEntity>
    @Query("SELECT * FROM accounts ORDER BY name") abstract fun observeAccounts(): Flow<List<AccountEntity>>
    @Query("DELETE FROM accounts") abstract suspend fun clearAccounts()
    @Insert abstract suspend fun insertAccounts(items: List<AccountEntity>)
    @Transaction open suspend fun replaceAccounts(items: List<AccountEntity>) { clearAccounts(); insertAccounts(items) }
}

data class WebhookState(val webhookCode: String?, val webhookStatus: String?, val webhookError: String?, val webhookSender: String?)

data class SentAssignment(val dedupKey: String, val walletRecordId: String?, val categoryId: String?)

@Database(
    entities = [
        TransactionEntity::class, UserRuleEntity::class, WalletRuleEntity::class,
        LearnedEntity::class, CategoryEntity::class, AccountEntity::class, LabelEntity::class,
        CategoryUsageEntity::class,
    ],
    version = 12,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): AppDao

    companion object {
        @Volatile private var instance: AppDatabase? = null
        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: RulesBackup(context).let { backup ->
                Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "tbc2wallet.db")
                    .addMigrations(*(1..11).map(::catchUp).toTypedArray())
                    .addCallback(backup.callback)
                    .build().also { backup.watch(it); instance = it }
            }
        }

        /**
         * Version 2 and 3 were reached by different branches (fake transactions; rule labels;
         * transfer rules), so a phone may be on any mix of them. Every old version jumps straight
         * to the current one and adds only what's missing.
         */
        private fun catchUp(from: Int) = object : Migration(from, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.addColumnIfMissing("transactions", "isFake", "INTEGER NOT NULL DEFAULT 0")
                db.addColumnIfMissing("transactions", "reversesKey", "TEXT")
                db.addColumnIfMissing("transactions", "countedInUsage", "INTEGER NOT NULL DEFAULT 0")
                db.addColumnIfMissing("transactions", "counterAmount", "TEXT")
                db.addColumnIfMissing("transactions", "counterCurrency", "TEXT")
                db.addColumnIfMissing("transactions", "source", "TEXT NOT NULL DEFAULT 'PUSH'")
                db.addColumnIfMissing("transactions", "alsoVia", "TEXT")
                db.addColumnIfMissing("transactions", "note", "TEXT")
                db.addColumnIfMissing("transactions", "sentNote", "TEXT")
                for (col in listOf("webhookCode", "webhookStatus", "webhookError", "webhookSender")) db.addColumnIfMissing("transactions", col, "TEXT")
                db.addColumnIfMissing("user_rules", "labelIds", "TEXT NOT NULL DEFAULT ''")
                db.addColumnIfMissing("user_rules", "labelNames", "TEXT NOT NULL DEFAULT ''")
                db.addColumnIfMissing("user_rules", "transferAccountId", "TEXT")
                db.addColumnIfMissing("user_rules", "transferAccountName", "TEXT")
                for (col in listOf("parentId", "groupId", "groupName", "color", "systemId")) db.addColumnIfMissing("categories", col, "TEXT")
                db.execSQL("CREATE TABLE IF NOT EXISTS labels (id TEXT NOT NULL, name TEXT NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE TABLE IF NOT EXISTS category_usage (categoryId TEXT NOT NULL, uses INTEGER NOT NULL, PRIMARY KEY(categoryId))")
            }
        }

        private fun SupportSQLiteDatabase.addColumnIfMissing(table: String, column: String, type: String) {
            val exists = query("PRAGMA table_info($table)").use { c ->
                val name = c.getColumnIndexOrThrow("name")
                generateSequence { if (c.moveToNext()) c.getString(name) else null }.any { it == column }
            }
            if (!exists) execSQL("ALTER TABLE $table ADD COLUMN $column $type")
        }
    }
}
