package com.os4.musiccover.island

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerConfigTest {
    @Test fun ordinaryNotificationsStayInTheSystemListByDefaultAndAfterUpgrade() {
        assertTrue(JSONObject(MiniPlayerConfig.defaultJson())
            .getBoolean(MiniPlayerConfig.NORMALS_IN_STACK))
        val oldConfig = JSONObject().put(MiniPlayerConfig.ENABLED, true)
            .put(MiniPlayerConfig.GROUP_NOTIFICATIONS_BY_APP, true)
        val upgraded = JSONObject(MiniPlayerConfig.normalizedJson(oldConfig.toString()))
        assertTrue(upgraded.getBoolean(MiniPlayerConfig.NORMALS_IN_STACK))
        assertTrue(upgraded.getBoolean(MiniPlayerConfig.ENABLED))
        // The temporarily disabled grouping preference is kept for switching back later.
        assertTrue(upgraded.getBoolean(MiniPlayerConfig.GROUP_NOTIFICATIONS_BY_APP))
    }

    @Test fun optingIntoOrdinaryIslandsSurvivesRepeatedSettingsReadsAndOtherChanges() {
        val saved = JSONObject(MiniPlayerConfig.defaultJson())
            .put(MiniPlayerConfig.NORMALS_IN_STACK, false).toString()
        val readBack = JSONObject(MiniPlayerConfig.normalizedJson(
            MiniPlayerConfig.normalizedJson(saved)))
        assertFalse(readBack.getBoolean(MiniPlayerConfig.NORMALS_IN_STACK))
        readBack.put(MiniPlayerConfig.NAV_KEEP_ON, true)
        val updated = JSONObject(MiniPlayerConfig.normalizedJson(readBack.toString()))
        assertFalse(updated.getBoolean(MiniPlayerConfig.NORMALS_IN_STACK))
        assertTrue(updated.getBoolean(MiniPlayerConfig.NAV_KEEP_ON))
    }

    @Test fun malformedOrdinaryNotificationPreferenceFallsBackToTheSystemList() {
        val malformed = JSONObject().put(MiniPlayerConfig.NORMALS_IN_STACK, JSONObject())
        assertTrue(JSONObject(MiniPlayerConfig.normalizedJson(malformed.toString()))
            .getBoolean(MiniPlayerConfig.NORMALS_IN_STACK))
    }

    @Test fun defaultsLeaveBothSwitchesAndShadeGlassOff() {
        val def = JSONObject(MiniPlayerConfig.defaultJson())
        assertFalse(def.getBoolean(MiniPlayerConfig.ENABLED))
        assertFalse(def.getBoolean(MiniPlayerConfig.SHORTCUT_DISCS))
        assertFalse(def.getBoolean(MiniPlayerConfig.SHADE_GLASS))
        assertFalse(MiniPlayerConfig.anyEnabled(def))
    }

    @Test fun upgradeWithoutShortcutDiscsInheritsEnabledState() {
        val wasOn = JSONObject(MiniPlayerConfig.normalizedJson(
            JSONObject().put(MiniPlayerConfig.ENABLED, true).toString()))
        assertTrue(wasOn.getBoolean(MiniPlayerConfig.ENABLED))
        assertTrue(wasOn.getBoolean(MiniPlayerConfig.SHORTCUT_DISCS))

        val wasOff = JSONObject(MiniPlayerConfig.normalizedJson(
            JSONObject().put(MiniPlayerConfig.ENABLED, false).toString()))
        assertFalse(wasOff.getBoolean(MiniPlayerConfig.ENABLED))
        assertFalse(wasOff.getBoolean(MiniPlayerConfig.SHORTCUT_DISCS))
    }

    @Test fun superIslandAndShortcutDiscsAreBidirectionallyIndependent() {
        val discsOnly = JSONObject(MiniPlayerConfig.normalizedJson(
            JSONObject().put(MiniPlayerConfig.ENABLED, false)
                .put(MiniPlayerConfig.SHORTCUT_DISCS, true).toString()))
        assertFalse(discsOnly.getBoolean(MiniPlayerConfig.ENABLED))
        assertTrue(discsOnly.getBoolean(MiniPlayerConfig.SHORTCUT_DISCS))
        assertTrue(MiniPlayerConfig.anyEnabled(discsOnly))

        val islandOnly = JSONObject(MiniPlayerConfig.normalizedJson(
            JSONObject().put(MiniPlayerConfig.ENABLED, true)
                .put(MiniPlayerConfig.SHORTCUT_DISCS, false).toString()))
        assertTrue(islandOnly.getBoolean(MiniPlayerConfig.ENABLED))
        assertFalse(islandOnly.getBoolean(MiniPlayerConfig.SHORTCUT_DISCS))
        assertTrue(MiniPlayerConfig.anyEnabled(islandOnly))

        val flippedIsland = JSONObject(MiniPlayerConfig.normalizedJson(
            discsOnly.put(MiniPlayerConfig.ENABLED, true).toString()))
        assertTrue(flippedIsland.getBoolean(MiniPlayerConfig.ENABLED))
        assertTrue(flippedIsland.getBoolean(MiniPlayerConfig.SHORTCUT_DISCS))

        val flippedDiscs = JSONObject(MiniPlayerConfig.normalizedJson(
            islandOnly.put(MiniPlayerConfig.ENABLED, false).toString()))
        assertFalse(flippedDiscs.getBoolean(MiniPlayerConfig.ENABLED))
        assertFalse(flippedDiscs.getBoolean(MiniPlayerConfig.SHORTCUT_DISCS))
    }

    @Test fun shadeGlassPreferencePersistsAndFallsBackToFalse() {
        val enabled = JSONObject(MiniPlayerConfig.normalizedJson(
            JSONObject().put(MiniPlayerConfig.SHADE_GLASS, true).toString()))
        assertTrue(enabled.getBoolean(MiniPlayerConfig.SHADE_GLASS))

        val malformed = JSONObject(MiniPlayerConfig.normalizedJson(
            JSONObject().put(MiniPlayerConfig.SHADE_GLASS, "bad").toString()))
        assertFalse(malformed.getBoolean(MiniPlayerConfig.SHADE_GLASS))
    }
}
