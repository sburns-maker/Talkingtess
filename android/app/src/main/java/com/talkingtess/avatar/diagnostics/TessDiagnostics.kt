package com.talkingtess.avatar.diagnostics

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight persistent ring buffer for targeted renderer, audio, microphone, and backend
 * diagnostics. Readable right inside Settings without ADB. Safe to call in JVM unit tests.
 */
object TessDiagnostics {
    private const val TAG = "TessDiag"
    private const val PREFS_NAME = "tess_renderer_diagnostics"
    private const val KEY_EVENTS = "events_log"
    private const val KEY_LAST_STAGE = "last_stage"
    private const val MAX_ENTRIES = 60

    private val lock = Any()
    private val entries = ArrayDeque<String>(MAX_ENTRIES)
    private val _logFlow = MutableStateFlow<List<String>>(emptyList())
    val logFlow: StateFlow<List<String>> = _logFlow.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        val ctx = context.applicationContext ?: context
        appContext = ctx
        synchronized(lock) {
            if (entries.isEmpty()) {
                val saved = runCatching {
                    ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .getString(KEY_EVENTS, null)
                }.getOrNull()
                if (!saved.isNullOrBlank()) {
                    saved.lineSequence()
                        .filter { it.isNotBlank() }
                        .toList()
                        .takeLast(MAX_ENTRIES)
                        .forEach { entries.addLast(it) }
                    _logFlow.value = entries.toList()
                }
            }
        }
    }

    fun record(category: String, message: String, syncPersist: Boolean = false) {
        val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        val line = "$ts [$category] $message"
        runCatching { Log.i(TAG, line) }
        val snapshot: String
        synchronized(lock) {
            if (entries.size >= MAX_ENTRIES) entries.removeFirst()
            entries.addLast(line)
            val list = entries.toList()
            _logFlow.value = list
            snapshot = list.joinToString("\n")
        }
        val ctx = appContext ?: return
        runCatching {
            val edit = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_EVENTS, snapshot)
            if (syncPersist) edit.commit() else edit.apply()
        }
    }

    fun checkpoint(stage: String) {
        record("GL", stage, syncPersist = true)
        val ctx = appContext ?: return
        runCatching {
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_STAGE, stage)
                .commit()
        }
    }

    fun lastStage(): String {
        val ctx = appContext ?: return "None"
        return runCatching {
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_LAST_STAGE, "None") ?: "None"
        }.getOrDefault("None")
    }

    fun formattedText(): String = synchronized(lock) {
        if (entries.isEmpty()) "No diagnostic events recorded yet." else entries.joinToString("\n")
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            _logFlow.value = emptyList()
        }
        val ctx = appContext ?: return
        runCatching {
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_EVENTS)
                .apply()
        }
    }
}
