package fr.tonorg.autoliker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class HumanTest {

    private val n = 10_000

    @Before
    fun setUp() {
        BotConfig.resetDefaults()
        Human.reseed(12345L)
    }

    private fun stdDev(values: List<Double>): Double {
        val mean = values.average()
        return sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size)
    }

    @Test
    fun gaussRespectsBounds() {
        repeat(n) {
            val v = Human.gauss(50.0, 100.0, 10.0, 90.0)
            assertTrue("hors bornes : $v", v in 10.0..90.0)
        }
    }

    @Test
    fun watchRespectsConfiguredBounds() {
        BotConfig.watchMinMs = 2_000L
        BotConfig.watchMaxMs = 25_000L
        val values = List(n) { Human.watch() }
        assertTrue(values.all { it in 2_000L..25_000L })
        assertTrue(stdDev(values.map { it.toDouble() }) > 0.0)
    }

    @Test
    fun watchMedianIsAroundNineSeconds() {
        val sorted = List(n) { Human.watch() }.sorted()
        val median = sorted[n / 2]
        assertTrue("médiane inattendue : $median", median in 7_500L..10_500L)
        assertTrue("queue trop courte", sorted[(n * 0.99).toInt()] > 20_000L)
    }

    @Test
    fun pressRespectsBounds() {
        val values = List(n) { Human.press() }
        assertTrue(values.all { it in 55L..175L })
        assertTrue(stdDev(values.map { it.toDouble() }) > 0.0)
    }

    @Test
    fun gapRespectsBounds() {
        val values = List(n) { Human.gap() }
        assertTrue(values.all { it in 320L..4_500L })
        assertTrue(stdDev(values.map { it.toDouble() }) > 0.0)
    }

    @Test
    fun jitterRespectsAmplitudeAndIsNotConstant() {
        val values = List(n) { Human.jitter(9.0) }
        assertTrue(values.all { abs(it) <= 9.0 })
        assertTrue(stdDev(values) > 0.0)
        assertEquals(0.0, Human.jitter(0.0), 0.0)
    }

    @Test
    fun likesFollowsConfiguredProbability() {
        BotConfig.likeProbability = 0.68
        val rate = List(n) { Human.likes() }.count { it }.toDouble() / n
        assertEquals(0.68, rate, 0.03)

        BotConfig.likeProbability = 0.0
        assertTrue(List(1_000) { Human.likes() }.none { it })
        BotConfig.likeProbability = 1.0
        assertTrue(List(1_000) { Human.likes() }.all { it })
    }

    @Test
    fun sessionAndPauseRespectConfiguredBounds() {
        BotConfig.sessionMinutesMin = 3
        BotConfig.sessionMinutesMax = 26
        BotConfig.pauseMinutesMin = 1
        BotConfig.pauseMinutesMax = 45
        val sessions = List(n) { Human.session() }
        val pauses = List(n) { Human.pause() }
        assertTrue(sessions.all { it in 3 * 60_000L..26 * 60_000L })
        assertTrue(pauses.all { it in 1 * 60_000L..45 * 60_000L })
        assertTrue(stdDev(sessions.map { it.toDouble() }) > 0.0)
        assertTrue(stdDev(pauses.map { it.toDouble() }) > 0.0)
    }

    @Test
    fun slipHappensAboutFourPercentOfTheTime() {
        val rate = List(n) { Human.slip() }.count { it }.toDouble() / n
        assertEquals(0.04, rate, 0.01)
    }

    @Test
    fun slipKindIsNeverNone() {
        val kinds = List(n) { Human.slipKind() }.toSet()
        assertTrue(Slip.NONE !in kinds)
        assertEquals(setOf(Slip.MISS, Slip.DOUBLE, Slip.BACK), kinds)
    }

    @Test
    fun sameSeedGivesSameResults() {
        fun sample(): List<Long> {
            Human.reseed(777L)
            return List(200) { Human.watch() + Human.press() + Human.gap() } +
                List(50) { Human.jitter(9.0).toLong() } +
                List(50) { if (Human.likes()) 1L else 0L }
        }
        assertEquals(sample(), sample())
    }

    @Test
    fun differentSeedsGiveDifferentResults() {
        Human.reseed(1L)
        val a = List(50) { Human.watch() }
        Human.reseed(2L)
        val b = List(50) { Human.watch() }
        assertTrue(a != b)
    }

    @Test
    fun activeHourWindowHandlesMidnightWrap() {
        BotConfig.activeStartHour = 8
        BotConfig.activeEndHour = 23
        assertTrue(BotConfig.isActiveHour(8))
        assertTrue(BotConfig.isActiveHour(22))
        assertTrue(!BotConfig.isActiveHour(23))
        assertTrue(!BotConfig.isActiveHour(3))

        BotConfig.activeStartHour = 22
        BotConfig.activeEndHour = 6
        assertTrue(BotConfig.isActiveHour(23))
        assertTrue(BotConfig.isActiveHour(2))
        assertTrue(!BotConfig.isActiveHour(12))
    }
}
