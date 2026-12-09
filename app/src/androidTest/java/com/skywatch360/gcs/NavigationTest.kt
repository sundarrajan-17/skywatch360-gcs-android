package com.skywatch360.gcs

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Instrumented: app launches, the menu opens every destination (closing after each choice), simulation banner is visible. */
@RunWith(AndroidJUnit4::class)
class NavigationTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    @Test
    fun allDestinationsOpen() {
        rule.onNodeWithTag("video_panel").assertIsDisplayed()
        rule.onNodeWithTag("map_panel").assertIsDisplayed()
        rule.onNodeWithTag("status_panel").assertIsDisplayed()
        rule.onNodeWithTag("sim_banner").assertIsDisplayed()
        rule.onNodeWithTag("cam_status").assertIsDisplayed()
        rule.onNodeWithTag("btn_track_stop").assertIsDisplayed()
        rule.onNodeWithTag("map_hud").assertIsDisplayed()
        // The TRACKING page is gone from the menu.
        rule.onNodeWithTag("btn_menu").performClick()
        rule.onAllNodesWithTag("nav_TRACKING").assertCountEquals(0)
        rule.onNodeWithTag("nav_FLIGHT").performClick()
        // STATUS folds independently of the map PiP; both can be open together.
        rule.onNodeWithTag("status_collapse").performClick()
        rule.onAllNodesWithTag("status_panel").assertCountEquals(0)
        rule.onNodeWithTag("pip_swap").assertIsDisplayed()
        rule.onNodeWithTag("status_restore").performClick()
        rule.onNodeWithTag("status_panel").assertIsDisplayed()
        mapOf("MAP" to "screen_map", "PAYLOAD" to "screen_payload", "MISSION" to "screen_mission", "SYSTEM" to "screen_system")
            .forEach { (nav, screen) ->
                rule.onNodeWithTag("btn_menu").performClick()
                rule.onNodeWithTag("nav_$nav").performClick()
                rule.waitForIdle()
                rule.onNodeWithTag(screen).assertIsDisplayed()
                rule.onNodeWithTag("current_page").assertTextContains(nav)
            }
        rule.onNodeWithTag("btn_menu").performClick()
        rule.onNodeWithTag("nav_FLIGHT").performClick()
        rule.waitForIdle()
        listOf("btn_arm", "btn_motor_test", "btn_takeoff", "btn_guided", "btn_follow", "btn_stop_follow", "btn_loiter", "btn_mission", "btn_rtl")
            .forEach { rule.onNodeWithTag(it).assertIsDisplayed() }
        // Swap video and map, then collapse and restore the picture-in-picture.
        rule.onNodeWithTag("pip_swap").performClick()
        rule.onNodeWithTag("pip_collapse").performClick()
        rule.onNodeWithTag("pip_restore").performClick()
        rule.onNodeWithTag("pip_swap").assertIsDisplayed()
        // SYSTEM: only the UDP port is editable for MAVLink; logs are export-only.
        rule.onNodeWithTag("btn_menu").performClick()
        rule.onNodeWithTag("nav_SYSTEM").performClick()
        rule.onNodeWithTag("set_mav_port").assertIsDisplayed()
        rule.onNodeWithTag("detected_vehicle").assertIsDisplayed()
        rule.onNodeWithTag("btn_export_logs").assertIsDisplayed()
    }
}
