package app.wakesteps.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

class SleepScoreTest {

    private val bedtime = Instant.parse("2026-10-18T23:00:00Z")
    private fun at(minutes: Long): Instant = bedtime.plus(Duration.ofMinutes(minutes))
    private fun span(from: Long, to: Long, stage: SleepStage) = StageSpan(at(from), at(to), stage)

    /** [hours] in bed: 10 minutes to drift off, light/deep/REM cycles, [wakeUps] 15-minute wake-ups, [stirs] brief stirs. */
    private fun night(hours: Double, wakeUps: Int = 1, stirs: Int = 4): SleepNight {
        val end = (hours * 60).toLong()
        val stages = mutableListOf(span(0, 10, SleepStage.AWAKE))
        var t = 10L
        val cycle = listOf(SleepStage.LIGHT to 30L, SleepStage.DEEP to 25L, SleepStage.LIGHT to 15L, SleepStage.REM to 20L)
        val gaps = (1..wakeUps).map { end * it / (wakeUps + 1) }.toMutableList()
        while (t < end) {
            for ((stage, minutes) in cycle) {
                if (t >= end) break
                if (gaps.isNotEmpty() && t >= gaps.first()) {
                    gaps.removeAt(0)
                    stages += span(t, minOf(t + 15, end), SleepStage.AWAKE)
                    t = minOf(t + 15, end)
                }
                stages += span(t, minOf(t + minutes, end), stage)
                t = minOf(t + minutes, end)
            }
        }
        val shorts = (1..stirs).map { span(40L + it * 37, 41L + it * 37, SleepStage.AWAKE) }
        return SleepNights.build(SleepSpan(at(0), at(end)), listOf(SleepSession(at(0), at(end), stages, shorts)))
    }

    @Test
    fun googlesBands() {
        assertEquals(SleepRating.EXCELLENT, SleepRating.of(90))
        assertEquals(SleepRating.GOOD, SleepRating.of(89))
        assertEquals(SleepRating.GOOD, SleepRating.of(80))
        assertEquals(SleepRating.FAIR, SleepRating.of(79))
        assertEquals(SleepRating.FAIR, SleepRating.of(60))
        assertEquals(SleepRating.POOR, SleepRating.of(59))
    }

    @Test
    fun estimatesLandWhereGooglesWould() {
        val typical = SleepScore.estimate(night(7.5))!!
        val long = SleepScore.estimate(night(8.6, wakeUps = 0, stirs = 2))!!
        val short = SleepScore.estimate(night(5.2, wakeUps = 2, stirs = 6))!!
        assertTrue("a typical night is fair to good, got $typical", typical in 68..85)
        assertTrue("a long, unbroken night is good or better, got $long", long >= 85)
        assertTrue("a short, broken night is poor, got $short", short < 60)
        assertTrue(long > typical && typical > short)
    }

    /** A sleep's stages from [from] to [to] minutes: a few minutes to drift off, then cycles, with one wake-up. */
    private fun sleepBetween(from: Long, to: Long): SleepSession {
        val stages = mutableListOf(span(from, from + 8, SleepStage.AWAKE))
        var t = from + 8
        val cycle = listOf(SleepStage.LIGHT to 28L, SleepStage.DEEP to 27L, SleepStage.LIGHT to 14L, SleepStage.REM to 18L, SleepStage.RESTLESS to 3L)
        var cycles = 0
        while (t < to) {
            for ((stage, minutes) in cycle) {
                if (t >= to) break
                val end = minOf(t + minutes, to)
                stages += span(t, end, stage)
                t = end
            }
            if (++cycles == 2 && t + 12 < to) {
                stages += span(t, t + 12, SleepStage.AWAKE)
                t += 12
            }
        }
        return SleepSession(at(from), at(to), stages)
    }

    @Test
    fun aNightSplitInTwoCountsAllItsSleepButNotAsUnbroken() {
        // Asleep 8:32 PM to 1:21 AM, up till 7:28 AM, asleep again till 12:15 PM: joined into one
        // night. Split sleep adding up to a full night rests about as well as one block, so all of
        // it counts for duration; the split only costs what unbroken sleep earns.
        val first = sleepBetween(0, 289)
        val second = sleepBetween(656, 943)
        val split = SleepNights.build(SleepSpan(at(0), at(943)), listOf(first, second))
        val whole = SleepNights.build(SleepSpan(at(0), at(550)), listOf(sleepBetween(0, 550)))
        val half = SleepNights.build(SleepSpan(at(656), at(943)), listOf(second))
        val parts = SleepScore.parts(split)!!
        val wholeParts = SleepScore.parts(whole)!!
        fun SleepNight.minutesAsleep() = asleep.toMinutes()
        assertEquals(whole.minutesAsleep().toDouble(), split.minutesAsleep().toDouble(), 15.0)
        assertTrue(parts.first { it.factor == ScoreFactor.DURATION }.quality >= wholeParts.first { it.factor == ScoreFactor.DURATION }.quality - 0.05f)
        assertTrue(parts.first { it.factor == ScoreFactor.INTERRUPTIONS }.quality < wholeParts.first { it.factor == ScoreFactor.INTERRUPTIONS }.quality)
        val splitScore = SleepScore.estimate(split)!!
        assertTrue("got $splitScore against ${SleepScore.estimate(whole)}", splitScore < SleepScore.estimate(whole)!!)
        assertTrue("got $splitScore against ${SleepScore.estimate(half)}", splitScore >= SleepScore.estimate(half)!! + 20)
    }

    /**
     * Google's own scores for the 35 nights it scored the current way (Oct 15 to Dec 1, 2026), with
     * its own figures for them: minutes asleep, restless, and awake in interruptions.
     */
    private val googles = listOf(
        Triple(270L, 14L, 9L) to 52, Triple(443L, 35L, 10L) to 71, Triple(412L, 20L, 11L) to 72, Triple(318L, 22L, 0L) to 66,
        Triple(543L, 34L, 24L) to 83, Triple(428L, 25L, 0L) to 82, Triple(573L, 26L, 10L) to 86, Triple(410L, 16L, 7L) to 74,
        Triple(409L, 22L, 0L) to 81, Triple(346L, 19L, 0L) to 70, Triple(469L, 22L, 9L) to 83, Triple(499L, 24L, 7L) to 84,
        Triple(249L, 14L, 0L) to 56, Triple(489L, 33L, 15L) to 78, Triple(589L, 35L, 0L) to 89, Triple(429L, 22L, 5L) to 73,
        Triple(379L, 14L, 0L) to 78, Triple(528L, 27L, 0L) to 87, Triple(352L, 15L, 0L) to 74, Triple(478L, 24L, 0L) to 84,
        Triple(504L, 27L, 6L) to 84, Triple(472L, 28L, 5L) to 82, Triple(320L, 14L, 6L) to 60, Triple(522L, 22L, 72L) to 78,
        Triple(277L, 21L, 5L) to 49, Triple(231L, 16L, 28L) to 44, Triple(394L, 21L, 48L) to 70, Triple(508L, 35L, 17L) to 82,
        Triple(317L, 15L, 0L) to 68, Triple(401L, 16L, 6L) to 74, Triple(421L, 33L, 44L) to 68, Triple(492L, 27L, 0L) to 85,
        Triple(589L, 29L, 32L) to 85, Triple(502L, 32L, 5L) to 82, Triple(530L, 37L, 60L) to 74,
    )

    @Test
    fun matchesGooglesScoresFromItsOwnFigures() {
        val misses = googles.map { (figures, score) -> SleepScore.estimate(figures.first, figures.second, figures.third) - score }
        assertEquals(35, misses.size)
        assertTrue("exact on ${misses.count { it == 0 }}", misses.count { it == 0 } >= 13)
        assertTrue("within a point on ${misses.count { kotlin.math.abs(it) <= 1 }}", misses.count { kotlin.math.abs(it) <= 1 } >= 29)
        assertTrue("within two on ${misses.count { kotlin.math.abs(it) <= 2 }}", misses.count { kotlin.math.abs(it) <= 2 } >= 33)
        assertTrue("never more than 4 out", misses.all { kotlin.math.abs(it) <= 4 })
    }

    @Test
    fun aWakeUpCostsAShortNightMoreThanALongOne() {
        // Nov 3 (7h 9m asleep, 5 minutes of wake-up) and Nov 16 (7h 52m, 5 minutes): 9 and 2 points.
        val short = SleepScore.estimate(429, 22, 0) - SleepScore.estimate(429, 22, 5)
        val long = SleepScore.estimate(472, 28, 0) - SleepScore.estimate(472, 28, 5)
        assertTrue("short $short, long $long", short >= 7 && long <= 3)
    }

    @Test
    fun everyFactorIsThere() {
        val parts = SleepScore.parts(night(7.5))!!
        assertEquals(ScoreFactor.entries, parts.map { it.factor })
        assertTrue(parts.all { it.quality in 0f..1f })
        assertEquals(1, parts.first { it.factor == ScoreFactor.FULL_AWAKENINGS }.count)
    }

    @Test
    fun noScoreWithoutStages() {
        val plain = SleepNights.build(SleepSpan(at(0), at(420)), listOf(SleepSession(at(0), at(420))))
        assertNull(SleepScore.estimate(plain))
    }

    @Test
    fun learnsFromRealScores() {
        assertEquals(ScoreCalibration.NONE, ScoreCalibration.fit(emptyList()))
        // A couple of scores: just an offset.
        val few = ScoreCalibration.fit(listOf(80 to 74, 70 to 62))
        assertEquals(1.0, few.slope, 0.0)
        assertEquals(-7.0, few.offset, 0.001)
        assertEquals(68, few.apply(75))
        // Enough for a line: the estimates run 5 high across the board.
        val many = ScoreCalibration.fit(listOf(90 to 85, 60 to 55, 75 to 70, 50 to 45, 85 to 80))
        assertEquals(65, many.apply(70))
        // It never leaves 0 to 100.
        assertEquals(100, ScoreCalibration(1.0, 20.0).apply(95))
    }
}
