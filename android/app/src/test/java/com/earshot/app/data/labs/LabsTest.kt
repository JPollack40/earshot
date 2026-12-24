package com.earshot.app.data.labs

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LabsTest {
    @Test fun onlyDebugBuildsAndOwnersSeeLabs() {
        assertTrue(Labs.visible(debugBuild = true, isOwner = false))
        assertTrue(Labs.visible(debugBuild = false, isOwner = true))
        assertFalse(Labs.visible(debugBuild = false, isOwner = false))
    }

    @Test fun readsIsOwnersAnswer() {
        assertTrue(Labs.isTrue("true"))
        assertTrue(Labs.isTrue(" true\n"))
        assertFalse(Labs.isTrue("false"))
        assertFalse(Labs.isTrue("null"))
    }
}
