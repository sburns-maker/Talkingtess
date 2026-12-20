package com.talkingtess.avatar.renderer

/**
 * One explicitly opted-in native rendering session. Persist the marker *before* any
 * JNI calls: fatal native signals cannot be caught by Kotlin. Never auto-retry an
 * interrupted session. A clean shutdown or background suspend clears the marker; a
 * killed foreground process does not.
 * All operations are called on the UI thread.
 */
internal class AvatarSessionGuard(
    private val readPending: () -> Boolean,
    private val writePending: (Boolean) -> Boolean,
) {
    val wasInterrupted: Boolean = readPending()
    private var ownsSession = false
    private var suspended = false

    fun begin(): Boolean {
        if (ownsSession || !writePending(true)) return false
        ownsSession = true
        suspended = false
        return true
    }

    /**
     * Clears the pending crash marker while the app is cleanly backgrounded so an OS
     * low-memory kill in the background is not falsely reported as a GPU crash.
     */
    fun suspendForBackground(): Boolean {
        if (!ownsSession || suspended) return false
        val ok = writePending(false)
        if (ok) suspended = true
        return ok
    }

    /**
     * Re-arms the pending marker before native rendering resumes after returning to foreground.
     * If persisting fails, drops session ownership and returns `false` so caller stays in Portrait mode.
     */
    fun resumeFromBackground(): Boolean {
        if (!ownsSession) return false
        if (!suspended) return true
        val ok = writePending(true)
        if (ok) {
            suspended = false
            return true
        }
        ownsSession = false
        suspended = false
        return false
    }

    fun finish(clean: Boolean): Boolean {
        if (!ownsSession) return false
        ownsSession = false
        val wasSuspended = suspended
        suspended = false
        return clean && (wasSuspended || writePending(false))
    }
}
