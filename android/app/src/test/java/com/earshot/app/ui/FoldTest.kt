package com.earshot.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FoldTest {
    @Test
    fun onlyAnUnfoldedPhoneOrTabletGetsTwoPanes() {
        assertTrue(Fold.isWide(707, 822)) // unfolded, upright
        assertTrue(Fold.isWide(822, 660)) // unfolded, on its side
        assertFalse(Fold.isWide(373, 900)) // the cover screen
        assertFalse(Fold.isWide(900, 373)) // the cover screen on its side
    }
}
