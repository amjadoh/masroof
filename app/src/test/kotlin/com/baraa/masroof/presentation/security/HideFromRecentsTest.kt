package com.baraa.masroof.presentation.security

import android.app.Activity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Regression: the list of open apps showed the figures the lock hides. */
@RunWith(RobolectricTestRunner::class)
class HideFromRecentsTest {
    private class Recording : Activity() {
        val shown = mutableListOf<Boolean>()
        override fun setRecentsScreenshotEnabled(enabled: Boolean) { shown += enabled }
    }

    @Test
    @Config(sdk = [35])
    fun theOpenAppsListFollowsTheLock() {
        val activity = Recording()
        activity.hideFromRecents(true)
        activity.hideFromRecents(false)
        assertEquals(listOf(false, true), activity.shown)
    }

    @Test
    @Config(sdk = [28])
    fun aPhoneThatCannotDoItIsLeftAlone() {
        val activity = Recording()
        activity.hideFromRecents(true)
        assertEquals(emptyList<Boolean>(), activity.shown)
    }
}
