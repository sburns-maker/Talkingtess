package com.talkingtess.avatar.ai

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CloudUsageSnapshot(
    val billingMonthKey: String = "",
    val totalRequests: Int = 0,
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
    val estimatedSpendUsd: Double = 0.0,
) {
    fun summaryLine(limitUsd: Float): String = String.format(
        Locale.US,
        "$%.4f / $%.2f · %d reqs (%d in / %d out tok)",
        estimatedSpendUsd,
        limitUsd.coerceAtLeast(0f),
        totalRequests,
        promptTokens,
        completionTokens,
    )
}

sealed class BudgetDecision {
    data object Allowed : BudgetDecision()
    data class LimitReached(val spentUsd: Double, val limitUsd: Float) : BudgetDecision()
}

interface UsageStore {
    fun load(): CloudUsageSnapshot
    fun save(snapshot: CloudUsageSnapshot)
}

class InMemoryUsageStore : UsageStore {
    private var current = CloudUsageSnapshot()
    override fun load(): CloudUsageSnapshot = current
    override fun save(snapshot: CloudUsageSnapshot) {
        current = snapshot
    }
}

class SharedPrefsUsageStore(context: Context) : UsageStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): CloudUsageSnapshot = CloudUsageSnapshot(
        billingMonthKey = prefs.getString(KEY_MONTH, "") ?: "",
        totalRequests = prefs.getInt(KEY_REQUESTS, 0),
        promptTokens = prefs.getLong(KEY_PROMPT_TOK, 0L),
        completionTokens = prefs.getLong(KEY_COMP_TOK, 0L),
        estimatedSpendUsd = Double.fromBits(prefs.getLong(KEY_SPEND_BITS, 0.0.toRawBits())),
    )

    override fun save(snapshot: CloudUsageSnapshot) {
        prefs.edit()
            .putString(KEY_MONTH, snapshot.billingMonthKey)
            .putInt(KEY_REQUESTS, snapshot.totalRequests)
            .putLong(KEY_PROMPT_TOK, snapshot.promptTokens)
            .putLong(KEY_COMP_TOK, snapshot.completionTokens)
            .putLong(KEY_SPEND_BITS, snapshot.estimatedSpendUsd.toRawBits())
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "talkingtess_cloud_usage"
        private const val KEY_MONTH = "billing_month"
        private const val KEY_REQUESTS = "total_requests"
        private const val KEY_PROMPT_TOK = "prompt_tokens"
        private const val KEY_COMP_TOK = "completion_tokens"
        private const val KEY_SPEND_BITS = "spend_usd_bits"
    }
}

/**
 * Tracks monthly optional cloud API token consumption and estimated USD spend,
 * enforcing user-configured spending caps with automatic month rollover.
 */
class CloudUsageTracker(
    private val store: UsageStore = InMemoryUsageStore(),
    private val monthKeyProvider: () -> String = {
        SimpleDateFormat("yyyy-MM", Locale.US).format(Date())
    },
) {
    private val lock = Any()
    private val _usage = MutableStateFlow(ensureCurrentMonth(store.load()))
    val usage: StateFlow<CloudUsageSnapshot> = _usage.asStateFlow()

    @Synchronized
    fun snapshot(): CloudUsageSnapshot {
        val current = ensureCurrentMonth(_usage.value)
        if (current != _usage.value) {
            _usage.value = current
            store.save(current)
        }
        return current
    }

    fun checkBudget(limitUsd: Float): BudgetDecision {
        if (limitUsd <= 0f) return BudgetDecision.Allowed
        val snap = snapshot()
        return if (snap.estimatedSpendUsd >= limitUsd.toDouble()) {
            BudgetDecision.LimitReached(snap.estimatedSpendUsd, limitUsd)
        } else {
            BudgetDecision.Allowed
        }
    }

    fun recordUsage(
        promptTokens: Int,
        completionTokens: Int,
        inputRatePer1MUsd: Float,
        outputRatePer1MUsd: Float,
    ): CloudUsageSnapshot = synchronized(lock) {
        val base = ensureCurrentMonth(_usage.value)
        val pTok = promptTokens.coerceAtLeast(0).toLong()
        val cTok = completionTokens.coerceAtLeast(0).toLong()
        val deltaUsd = (pTok / 1_000_000.0) * inputRatePer1MUsd.coerceAtLeast(0f) +
            (cTok / 1_000_000.0) * outputRatePer1MUsd.coerceAtLeast(0f)
        val updated = base.copy(
            totalRequests = base.totalRequests + 1,
            promptTokens = base.promptTokens + pTok,
            completionTokens = base.completionTokens + cTok,
            estimatedSpendUsd = base.estimatedSpendUsd + deltaUsd,
        )
        _usage.value = updated
        store.save(updated)
        updated
    }

    fun resetUsage(): CloudUsageSnapshot = synchronized(lock) {
        val reset = CloudUsageSnapshot(billingMonthKey = monthKeyProvider())
        _usage.value = reset
        store.save(reset)
        reset
    }

    private fun ensureCurrentMonth(existing: CloudUsageSnapshot): CloudUsageSnapshot {
        val nowMonth = monthKeyProvider()
        return if (existing.billingMonthKey == nowMonth) {
            existing
        } else {
            CloudUsageSnapshot(billingMonthKey = nowMonth)
        }
    }
}
