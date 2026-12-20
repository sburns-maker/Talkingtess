package com.talkingtess.avatar.renderer

/**
 * One explicitly opted-in native rendering session. Persist the marker *before* any
 * JNI calls: fatal native signals cannot be caught by Kotlin. Never auto-retry an
 * interrupted session. A clean shutdown clears the marker; a killed process does not.
 * All operations are called on the UI thread.
 */
internal class AvatarSessionGuard(
    private val readPending: () -> Boolean,
    private val writePending: (Boolean) -> Boolean,
) {
    val wasInterrupted: Boolean = readPending()
    private var ownsSession = false

    fun begin(): Boolean {
        if (ownsSession || !writePending(true)) return false
        ownsSession = true
        return true
    }

    fun finish(clean: Boolean): Boolean {
        if (!ownsSession) return false
        ownsSession = false
        return clean && writePending(false)
    }
}
