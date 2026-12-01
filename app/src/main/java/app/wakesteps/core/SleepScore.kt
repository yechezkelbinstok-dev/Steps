package app.wakesteps.core

import java.time.LocalDate
import kotlin.math.roundToInt

/** Google's rating bands for a sleep score. */
enum class SleepRating(val from: Int) {
    EXCELLENT(90), GOOD(80), FAIR(60), POOR(0);

    companion object {
        fun of(score: Int): SleepRating = entries.first { score >= it.from }
    }
}

/**
 * The six things Google's sleep page lists for a night, in the order its app lists them, with how
 * much of the estimate each carries (out of 1). Fitted to Google's own scores, only how long you
 * slept, how restless you were and how long you were woken move it; time to sound sleep, sound
 * sleep and full awakenings (0) are shown as Google shows them.
 */
enum class ScoreFactor(val weight: Float) {
    DURATION(0.60f),
    TIME_TO_SOUND_SLEEP(0f),
    SOUND_SLEEP(0f),
    RESTLESSNESS(0.18f),
    FULL_AWAKENINGS(0f),
    INTERRUPTIONS(0.22f),
}

/**
 * How one factor went: its measure (minutes, or a count) and how well it did, from 0 (poorly) to
 * 1 (as good as it gets). Not [measured] means it stands in for a measure the app couldn't take
 * (sound sleep without heart rate): good enough to show roughly, not to show as measured.
 */
data class ScorePart(val factor: ScoreFactor, val minutes: Long, val count: Int, val quality: Float, val measured: Boolean = true)

/**
 * An estimate of Google's sleep score, fitted to Google's own scores and figures for the 35 nights
 * it scored the current way (Oct 15 to Dec 1, 2026): within 2 points of Google on 94% of them
 * when each is left out of the fit and checked against it, and on the nose on about a third.
 *
 * - How long you slept: about 1.5 points for every 10 minutes asleep up to 7 hours, about 0.4
 *   after. Google: "the longer you sleep, the higher your score."
 * - Any wake-up long enough to count as an interruption (over 5 minutes): 1.9 points, and 5.5
 *   more under 7½ hours asleep (a long night shrugs one off; a shorter one doesn't), then a
 *   point for every 10 minutes awake in them (up to an hour and a half).
 * - Restlessness, as a share of the time asleep (Google judges it by "how much sleep you
 *   actually got"): 1.3 points for every 1%.
 *
 * Time to sound sleep and sound sleep made no difference Google's scores showed, so they don't
 * move it. Google's earlier way (to Oct 14: four quality items, not five) scored some nights quite
 * differently. [ScoreCalibration] corrects for how the app's own measures run against Google's.
 *
 * Like Google, there's no score for a night without stages.
 */
object SleepScore {

    /**
     * Bumped whenever the estimates change meaning (2: sound sleep from heart rate; 4: the formula
     * fitted to Google's scores), so the estimates kept beside entered scores are worked out again
     * rather than learnt from as they were.
     */
    const val MODEL = 4

    /** From this morning on Google scores nights the current way; the estimates learn only from those. */
    val CURRENT_SINCE: LocalDate = LocalDate.of(2026, 10, 15)

    private const val BASE = 27.41
    private const val PER_MINUTE = 0.1467
    private const val PER_MINUTE_AFTER = 0.0403
    private const val SEVEN_HOURS = 420L
    private const val INTERRUPTED = 1.88
    private const val INTERRUPTED_SHORT = 5.52
    private const val SHORT_NIGHT = 450L
    private const val PER_MINUTE_INTERRUPTED = 0.0942
    private const val MOST_MINUTES_INTERRUPTED = 90L
    private const val RESTLESS_SHARE = 128.08
    private const val MOST_RESTLESS_SHARE = 0.15

    /** What [asleep] minutes asleep earn, before anything is taken off. */
    fun duration(asleep: Long): Double =
        BASE + PER_MINUTE * minOf(asleep, SEVEN_HOURS) + PER_MINUTE_AFTER * maxOf(0L, asleep - SEVEN_HOURS)

    /** What [interrupted] minutes of wake-ups cost a night of [asleep] minutes asleep. */
    fun interruptionCost(asleep: Long, interrupted: Long): Double =
        if (interrupted <= 0) 0.0 else INTERRUPTED + (if (asleep < SHORT_NIGHT) INTERRUPTED_SHORT else 0.0) +
            PER_MINUTE_INTERRUPTED * minOf(interrupted, MOST_MINUTES_INTERRUPTED)

    /** What [restless] minutes of restlessness cost a night of [asleep] minutes asleep. */
    fun restlessCost(asleep: Long, restless: Long): Double =
        RESTLESS_SHARE * (restless.toDouble() / asleep.coerceAtLeast(1)).coerceAtMost(MOST_RESTLESS_SHARE)

    /** The estimate from Google's own measures, 0 to 100. */
    fun estimate(asleep: Long, restless: Long, interrupted: Long): Int =
        (duration(asleep) - interruptionCost(asleep, interrupted) - restlessCost(asleep, restless)).roundToInt().coerceIn(0, 100)

    /**
     * How each factor went. With [google]'s own figures for the night, those stand in for the
     * app's measures (to show them as Google has them); the estimate always uses the app's own.
     */
    fun parts(night: SleepNight, google: GoogleFigures? = null): List<ScorePart>? {
        if (!night.staged) return null
        val asleep = night.asleep.toMinutes()
        val sound = (google?.sound ?: night.soundSleep).toMinutes()
        val toSound = (google?.timeToSound ?: night.timeToSoundSleep ?: night.inBed).toMinutes()
        val restless = (google?.restlessness ?: night.time(SleepStage.RESTLESS)).toMinutes()
        val awakenings = night.fullAwakenings
        val interrupted = (google?.interruptions ?: night.interruptions).toMinutes()
        val measured = google != null || night.soundMeasured
        // Each counted factor lit as far as it kept its points: 3 hours to 10 asleep, and what
        // restlessness and wake-ups took of the most they could.
        val slept = ((duration(asleep) - duration(180)) / (duration(600) - duration(180))).toFloat()
        val mostInterruption = INTERRUPTED + INTERRUPTED_SHORT + PER_MINUTE_INTERRUPTED * MOST_MINUTES_INTERRUPTED
        return listOf(
            ScorePart(ScoreFactor.DURATION, asleep, 0, slept.coerceIn(0f, 1f)),
            // Shown as Google's ranges have them: within 5 minutes is ideal, 45 or more poor.
            ScorePart(ScoreFactor.TIME_TO_SOUND_SLEEP, toSound, 0, 1f - ramp(toSound, 5, 45), measured),
            // An hour poor, four full.
            ScorePart(ScoreFactor.SOUND_SLEEP, sound, 0, ramp(sound, 60, 240), measured),
            ScorePart(
                ScoreFactor.RESTLESSNESS, restless, night.restlessMoments,
                (1 - restlessCost(asleep, restless) / (RESTLESS_SHARE * MOST_RESTLESS_SHARE)).toFloat().coerceIn(0f, 1f),
            ),
            // "Zero is ideal, but fewer than two is considered good for most people."
            ScorePart(ScoreFactor.FULL_AWAKENINGS, 0, awakenings, listOf(1f, 0.85f, 0.7f, 0.5f, 0.35f).getOrElse(awakenings) { 0.2f }),
            ScorePart(
                ScoreFactor.INTERRUPTIONS, interrupted, awakenings,
                (1 - interruptionCost(asleep, interrupted) / mostInterruption).toFloat().coerceIn(0f, 1f),
            ),
        )
    }

    /** The estimate, 0 to 100, before any calibration, from the app's own measures; null without stages. */
    fun estimate(night: SleepNight): Int? {
        if (!night.staged) return null
        return estimate(night.asleep.toMinutes(), night.time(SleepStage.RESTLESS).toMinutes(), night.interruptions.toMinutes())
    }

    /** 0 at [from] or below, 1 at [to] or above, straight in between. */
    private fun ramp(value: Long, from: Long, to: Long): Float = ((value - from).toFloat() / (to - from)).coerceIn(0f, 1f)
}

/**
 * Learns how the estimates compare with the real scores the user entered, and corrects for it:
 * with a few scores just an offset (the estimates run 6 high, say), from [LINE_FROM] on a full
 * line, with its slope held near 1 so a handful of nights can't bend it wildly.
 */
data class ScoreCalibration(val slope: Double, val offset: Double) {

    fun apply(estimate: Int): Int = (slope * estimate + offset).roundToInt().coerceIn(0, 100)

    companion object {
        val NONE = ScoreCalibration(1.0, 0.0)
        private const val LINE_FROM = 4

        /** Learns from the most recent (estimate, real score) pairs. */
        fun fit(pairs: List<Pair<Int, Int>>): ScoreCalibration {
            val recent = pairs.takeLast(30)
            if (recent.isEmpty()) return NONE
            val mx = recent.map { it.first.toDouble() }.average()
            val my = recent.map { it.second.toDouble() }.average()
            if (recent.size < LINE_FROM) return ScoreCalibration(1.0, my - mx)
            val sxx = recent.sumOf { (it.first - mx) * (it.first - mx) }
            val sxy = recent.sumOf { (it.first - mx) * (it.second - my) }
            // Pull the slope towards 1, more so when the estimates barely vary.
            val pull = 400.0
            val slope = ((sxy + pull) / (sxx + pull)).coerceIn(0.6, 1.6)
            return ScoreCalibration(slope, my - slope * mx)
        }
    }
}

/** A night's score as shown: the user's real one when entered, else the calibrated estimate. */
data class NightScore(val value: Int, val fromGoogle: Boolean) {
    val rating: SleepRating get() = SleepRating.of(value)
}
