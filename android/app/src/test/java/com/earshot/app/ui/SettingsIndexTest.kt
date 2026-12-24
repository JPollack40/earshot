package com.earshot.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsIndexTest {
    @Test fun everyGroupExistsOnTheSettingsPage() {
        for (e in SettingsIndex.ENTRIES) {
            val t = e.target
            if (t is SettingTarget.Group) assertTrue("${e.label}: ${t.name}", t.name in SettingsSearch.GROUPS.keys)
        }
    }

    @Test fun bestMatchFirst() {
        assertEquals("Smart Speed", SettingsIndex.search("smart speed").first().label)
        assertEquals("Speed", SettingsIndex.search("speed").first().label)
        assertEquals("Keep Earshot running", SettingsIndex.search("battery").first().label)
    }

    @Test fun findsOtherPages() {
        val car = SettingsIndex.search("android auto").first()
        assertEquals(SettingTarget.Page(Screen.CarSetup), car.target)
        assertTrue(SettingsIndex.search("opml").any { it.target == SettingTarget.Page(Screen.Add) })
    }

    @Test fun nothingForNonsense() {
        assertTrue(SettingsIndex.search("zzzqqq").isEmpty())
    }
}
