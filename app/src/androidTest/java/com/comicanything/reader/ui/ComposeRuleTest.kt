package com.comicanything.reader.ui

import android.os.Looper
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

/** The screens under test must run the way they do in the app, or they crash at random. */
class ComposeRuleTest {

    @get:Rule
    val composeTestRule = createMainThreadComposeRule()

    @Test
    fun screenCoroutinesComeBackToTheMainThreadAfterBackgroundWork() {
        val resumedOn = AtomicReference<Thread>()
        composeTestRule.setContent {
            LaunchedEffect(Unit) {
                withContext(Dispatchers.IO) { Thread.sleep(100) }
                resumedOn.set(Thread.currentThread())
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000) { resumedOn.get() != null }

        assertEquals(Looper.getMainLooper().thread, resumedOn.get())
    }
}
