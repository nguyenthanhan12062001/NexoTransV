package com.nexo.transvideo

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "vi-w960dp-h540dp-land")
class NexoTransVAppRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `app launches into home screen and navigates to model manager and settings`() {
        assertEquals("2.0.12", BuildConfig.VERSION_NAME)
        assertEquals(28, BuildConfig.VERSION_CODE)

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertNotNull(ContextCompat.getDrawable(context, R.mipmap.ic_launcher))
        assertNotNull(ContextCompat.getDrawable(context, R.mipmap.ic_launcher_round))
        assertNotNull(ContextCompat.getDrawable(context, R.drawable.ic_launcher_background))
        assertNotNull(ContextCompat.getDrawable(context, R.drawable.ic_launcher_foreground))
        assertNotNull(ContextCompat.getDrawable(context, R.drawable.ic_launcher_monochrome))
        assertNotNull(ContextCompat.getDrawable(context, R.drawable.ic_stat_nexotransv))

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("brand_logo_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("create_project_button").assertIsDisplayed()
        composeRule.onNodeWithTag("manage_models_button").assertDoesNotExist()

        // Navigate to Settings -> Models Hub -> back to Settings
        composeRule.onNodeWithTag("home_settings_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_manage_models_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("models_back_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Switch theme to Light and verify About Nguyen Thanh An
        composeRule.onNodeWithTag("theme_mode_light").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("settings_about_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Tác giả: Nguyen Thanh An").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("create_project_button").assertIsDisplayed()
    }
}
