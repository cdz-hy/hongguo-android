package com.hongguo.android

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/** Verifies the simplified update UI opens cleanly without acceleration/proxy channel controls. */
@RunWith(AndroidJUnit4::class)
class UpdateSourceUiTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var preferences: SharedPreferences

    private val preferenceGuard = object : TestRule {
        override fun apply(base: Statement, description: Description): Statement = object : Statement() {
            override fun evaluate() {
                val context = InstrumentationRegistry.getInstrumentation().targetContext
                preferences = context.getSharedPreferences("app_updates", Context.MODE_PRIVATE)
                val hadAutomatic = preferences.contains("automatic_checks")
                val originalAutomatic = preferences.getBoolean("automatic_checks", true)
                try {
                    assertTrue(preferences.edit().putBoolean("automatic_checks", false).commit())
                    base.evaluate()
                } finally {
                    val restore = preferences.edit()
                    if (hadAutomatic) restore.putBoolean("automatic_checks", originalAutomatic) else restore.remove("automatic_checks")
                    assertTrue("Restore update preferences after Activity teardown", restore.commit())
                }
            }
        }
    }

    @get:Rule val rules: TestRule = RuleChain.outerRule(preferenceGuard).around(compose)

    @Test fun updateDialogOpensWithoutProxyChannelControls() {
        lateinit var model: UpdateViewModel
        compose.runOnIdle { model = ViewModelProvider(compose.activity)[UpdateViewModel::class.java] }
        try {
            compose.onNodeWithTag("nav_mine").performClick()
            compose.onNodeWithTag("my_about").performScrollTo().performClick()
            assertEquals(0, compose.onAllNodesWithTag("about_update_source").fetchSemanticsNodes().size)

            compose.onNodeWithTag("update_check").performScrollTo().performClick()
            compose.onNodeWithTag("update_dialog").assertExists()
            assertEquals(0, compose.onAllNodesWithTag("update_route_toggle").fetchSemanticsNodes().size)
            assertTrue(model.state.value.visible)
            assertFalse(model.state.value.automaticChecksEnabled)
        } finally {
            compose.runOnIdle { model.dismiss() }
        }
    }
}
