package io.github.miuzarte.scrcpyforandroid.mic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MicInjectionRulesTest {
    @Test
    fun appUidRange() {
        assertTrue(MicFilter.isAppUid(10000))
        assertTrue(MicFilter.isAppUid(19999))
        assertTrue(MicFilter.isAppUid(14567))
        // multiuser uid carries a user offset
        assertTrue(MicFilter.isAppUid(10000 + 100000))
        assertTrue(MicFilter.isAppUid(19999 + 200000))
        assertFalse(MicFilter.isAppUid(9999))
        assertFalse(MicFilter.isAppUid(20000))
        assertFalse(MicFilter.isAppUid(2000))
        assertFalse(MicFilter.isAppUid(1000))
        assertFalse(MicFilter.isAppUid(0))
        assertFalse(MicFilter.isAppUid(-1))
    }

    @Test
    fun ordinarySources() {
        assertTrue(MicFilter.isOrdinarySource(0))
        assertTrue(MicFilter.isOrdinarySource(1))
        assertTrue(MicFilter.isOrdinarySource(5))
        assertTrue(MicFilter.isOrdinarySource(6))
        assertTrue(MicFilter.isOrdinarySource(7))
        assertTrue(MicFilter.isOrdinarySource(9))
        assertFalse(MicFilter.isOrdinarySource(4)) // VOICE_CALL
        assertFalse(MicFilter.isOrdinarySource(8)) // FM_TUNER
        assertFalse(MicFilter.isOrdinarySource(10)) // VOICE_PERFORMANCE
        assertFalse(MicFilter.isOrdinarySource(99))
    }

    @Test
    fun allowedUidsFiltersEverything() {
        val recordings = listOf(
            MicFilter.Recording(10123, 7, false), // voice app, allowed
            MicFilter.Recording(10124, 1, true), // silenced
            MicFilter.Recording(10125, 1, false), // no RECORD_AUDIO
            MicFilter.Recording(2000, 1, false), // shell/system uid, not an app
            MicFilter.Recording(10126, 4, false), // VOICE_CALL source
            MicFilter.Recording(10123, 1, false), // duplicate uid
            MicFilter.Recording(10127, 5, false), // camera recording, allowed
        )
        val permitted = setOf(10123, 10124, 10126, 10127)
        val allowed = MicFilter.allowedUids(recordings, permitted)
        assertEquals(linkedSetOf(10123, 10127), allowed)
    }

    @Test
    fun guardParseOnlyHonorsSameBoot() {
        assertEquals(10, MicRouteGuard.parsePreviousMark("boot-a 10\n", "boot-a"))
        assertEquals(8, MicRouteGuard.parsePreviousMark("boot-a 8\n", "boot-a"))
        assertEquals(0, MicRouteGuard.parsePreviousMark("boot-a 10\n", "boot-b"))
        assertEquals(0, MicRouteGuard.parsePreviousMark("", "boot-a"))
        assertEquals(0, MicRouteGuard.parsePreviousMark("garbage", "boot-a"))
        assertEquals(0, MicRouteGuard.parsePreviousMark("boot-a notanint", "boot-a"))
        assertEquals(0, MicRouteGuard.parsePreviousMark("boot-a 10\n", ""))
    }

    @Test
    fun guardDefersOnlyOnInProgressMarks() {
        assertTrue(MicRouteGuard.shouldDefer(MicRouteGuard.MARK_REGISTERING))
        assertTrue(MicRouteGuard.shouldDefer(MicRouteGuard.MARK_STARTING))
        assertTrue(MicRouteGuard.shouldDefer(MicRouteGuard.MARK_ACTIVE))
        assertFalse(MicRouteGuard.shouldDefer(0))
        assertFalse(MicRouteGuard.shouldDefer(7))
        assertFalse(MicRouteGuard.shouldDefer(11))
    }

    @Test
    fun guardFileRoundTrip() {
        val state = File.createTempFile("scrcpy-mic-route", ".state")
        try {
            val guard = MicRouteGuard(state, "boot-x")
            assertEquals(0, guard.previousFailure())
            guard.mark(MicRouteGuard.MARK_ACTIVE)
            // a fresh helper (same boot) sees the dirty state
            assertEquals(MicRouteGuard.MARK_ACTIVE, MicRouteGuard(state, "boot-x").previousFailure())
            // next boot ignores it
            assertEquals(0, MicRouteGuard(state, "boot-y").previousFailure())
            guard.clear()
            assertEquals(0, MicRouteGuard(state, "boot-x").previousFailure())
        } finally {
            state.delete()
        }
    }
}
