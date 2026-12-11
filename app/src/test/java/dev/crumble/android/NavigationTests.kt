package dev.crumble.android

import dev.crumble.android.model.Route
import dev.crumble.android.model.attentionChat
import dev.crumble.android.model.SETTINGS_PAGES
import dev.crumble.android.model.WORKSPACE_PAGES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationTests {
    @Test
    fun newChatReturnsHomeWithoutOpeningAChatAttentionTarget() {
        assertNull(Route.NewChat.parent)
        assertNull(Route.NewChat.attentionChat())
    }

    @Test
    fun onlyBotChatRoutesPublishAChatAttentionTarget() {
        assertEquals("a1", Route.AgentChat("a1").attentionChat())
        (WORKSPACE_PAGES + SETTINGS_PAGES + Route.Account + Route.Settings).forEach {
            assertNull(it.attentionChat())
        }
        assertNull((null as Route?).attentionChat())
    }

    @Test
    fun theWorkspaceHoldsOnlyTheWebsiteSidebarPages() {
        assertEquals(listOf(Route.Memory, Route.Tasks, Route.Activity), WORKSPACE_PAGES)
        assertTrue(WORKSPACE_PAGES.none { it in SETTINGS_PAGES })
    }

    @Test
    fun settingsPagesReturnToTheSettingsList() {
        SETTINGS_PAGES.forEach { assertEquals(Route.Settings, it.parent) }
    }

    @Test
    fun workspacePagesAndSettingsReturnToTheAccountMenu() {
        (WORKSPACE_PAGES + Route.Settings).forEach { assertEquals(Route.Account, it.parent) }
    }

    @Test
    fun chatsAndTheAccountMenuReturnHome() {
        listOf(Route.Account, Route.AgentChat("a1")).forEach { assertNull(it.parent) }
    }
}
