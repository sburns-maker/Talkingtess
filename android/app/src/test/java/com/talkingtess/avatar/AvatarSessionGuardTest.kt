package com.talkingtess.avatar

import com.talkingtess.avatar.renderer.AvatarSessionGuard
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarSessionGuardTest {
    private class Store(var pending: Boolean = false, var writable: Boolean = true) {
        val writes = mutableListOf<Boolean>()
        fun guard() = AvatarSessionGuard({ pending }) {
            writes.add(it)
            if (writable) {
                pending = it
                true
            } else false
        }
    }

    @Test fun safeLaunchDoesNotWriteOrAutomaticallyRetryNativeRenderer() {
        val store = Store(pending = true)
        val guard = store.guard()
        assertTrue(guard.wasInterrupted)
        assertTrue(store.writes.isEmpty())
        assertFalse(guard.finish(clean = true))
        assertTrue(store.pending)
    }

    @Test fun optInWritesMarkerBeforeRendererAndRejectsDuplicateSession() {
        val store = Store()
        val guard = store.guard()
        assertFalse(guard.wasInterrupted)
        assertTrue(guard.begin())
        assertTrue(store.pending)
        assertFalse(guard.begin())
        assertTrue(store.writes == listOf(true))
        assertTrue(guard.finish(clean = true))
        assertFalse(store.pending)
        assertFalse(guard.finish(clean = true))
    }

    @Test fun processDeathOrIncompleteTeardownPreservesMarkerForNextLaunch() {
        val store = Store()
        assertTrue(store.guard().begin())
        val restarted = store.guard()
        assertTrue(restarted.wasInterrupted)
        assertTrue(restarted.begin())
        assertFalse(restarted.finish(clean = false))
        assertTrue(store.guard().wasInterrupted)
    }

    @Test fun storageFailurePreventsUnsafeNativeStartup() {
        val store = Store(writable = false)
        val guard = store.guard()
        assertFalse(guard.begin())
        assertFalse(guard.finish(clean = true))
        assertFalse(store.pending)
    }

    @Test fun backgroundSuspendClearsMarkerAndResumeReArmsIt() {
        val store = Store()
        val guard = store.guard()
        assertTrue(guard.begin())
        assertTrue(store.pending)

        // Clean backgrounding clears marker so OS low-memory kill isn't mistaken for GPU crash
        assertTrue(guard.suspendForBackground())
        assertFalse(store.pending)
        assertFalse(guard.suspendForBackground()) // idempotent

        // Reopening re-arms marker before native frames resume
        assertTrue(guard.resumeFromBackground())
        assertTrue(store.pending)
        // A crash after resuming foreground must be flagged on next launch
        assertTrue(store.guard().wasInterrupted)

        assertTrue(guard.finish(clean = true))
        assertFalse(store.pending)
    }

    @Test fun resumeStorageFailureDropsOwnershipAndStaysSafe() {
        val store = Store()
        val guard = store.guard()
        assertTrue(guard.begin())
        assertTrue(guard.suspendForBackground())
        store.writable = false
        assertFalse(guard.resumeFromBackground())
        assertFalse(guard.finish(clean = true))
    }
}
