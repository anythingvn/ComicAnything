package com.comicanything.reader.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.test.StandardTestDispatcher

/**
 * Use this instead of `createAndroidComposeRule`. By default that rule resumes a screen's
 * coroutines on whichever thread woke them, so a page decoded in the background carries on
 * scrolling the list off the main thread -- which crashes at random, and can't happen in the app.
 * A StandardTestDispatcher brings them back to the main thread first.
 */
@OptIn(ExperimentalTestApi::class)
fun createMainThreadComposeRule() =
    createAndroidComposeRule<ComponentActivity>(effectContext = StandardTestDispatcher())
