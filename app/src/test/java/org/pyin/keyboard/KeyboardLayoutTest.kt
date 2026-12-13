package org.pyin.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyboardLayoutTest {
    @Test fun symbolPagesFollowMBoardOrder() {
        assertEquals(listOf("၁၂၃၄၅၆၇၈၉၀", "@#\$_&-+()/", "=%<>[]{}\\|", "*\"':;!?"),
            KeyboardLayout.symbols(myanmar = true, second = false).map { it.joinToString("") })
        assertEquals("1234567890",
            KeyboardLayout.symbols(myanmar = false, second = false).first().joinToString(""))
        assertEquals(listOf("~`±•√π÷×§∆", "£¢€¥^°=≠…—", "%©®™✓[]"),
            KeyboardLayout.symbols(myanmar = false, second = true).map { it.joinToString("") })
    }

    @Test fun longPressAndNumberRowPreserveReferencePositions() {
        assertEquals(listOf("ဥ", "က္က", "က္ခ"),
            KeyboardLayout.alternatives(myanmar = true, shifted = false, row = 1, column = 6))
        assertEquals("ဩ", KeyboardLayout.letters(myanmar = true, shifted = true, numberRow = true)[0][5])
        assertEquals("၆", KeyboardLayout.letters(myanmar = true, shifted = true, numberRow = false)[0][5])
    }

    @Test fun holdAndReleaseUsesTheDefaultAlternate() {
        val burmese = KeyboardLayout.alternatives(myanmar = true, shifted = false, row = 1, column = 6)
        assertEquals("ဥ", burmese[KeyboardLayout.defaultAlternateIndex("က", burmese)])
        assertEquals(listOf("0"),
            KeyboardLayout.alternatives(myanmar = true, shifted = false, row = 0, column = 9))
        val period = KeyboardLayout.periodChoices(myanmar = true)
        assertEquals(".", period[KeyboardLayout.defaultAlternateIndex("။", period)])
    }
}
