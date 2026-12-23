package fr.tonorg.autoliker

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class BotConfigSpeedTest {
    @After fun restoreDefaults() { BotConfig.resetDefaults() }

    @Test
    fun speedPresetsAreOrderedAndVeryFastRemainsBounded() {
        BotConfig.applySpeed(0)
        val slow = BotConfig.watchMedianMs
        BotConfig.applySpeed(1)
        val normal = BotConfig.watchMedianMs
        BotConfig.applySpeed(2)
        val fast = BotConfig.watchMedianMs
        BotConfig.applySpeed(3)
        val veryFast = BotConfig.watchMedianMs

        assertEquals(9_000L, slow)
        assertEquals(4_000L, normal)
        assertEquals(1_500L, fast)
        assertEquals(900L, veryFast)
        assertEquals(400L, BotConfig.watchMinMs)
        assertEquals(3_000L, BotConfig.watchMaxMs)
        assertEquals(0.30, BotConfig.gapScale, 0.0001)
    }

    @Test
    fun speedPresetClampsInvalidValues() {
        BotConfig.applySpeed(99)
        assertEquals(3, BotConfig.speed)
        BotConfig.applySpeed(-10)
        assertEquals(0, BotConfig.speed)
    }
}
