package app.wakesteps.data

import app.wakesteps.core.NightScore
import app.wakesteps.core.SleepNight
import app.wakesteps.core.SleepScore
import java.time.LocalDate
import java.time.ZoneId

/** The morning a night ended: how Google Health dates a night's sleep score. */
fun SleepNight.wakeDate(zone: ZoneId = ZoneId.systemDefault()): LocalDate = end.atZone(zone).toLocalDate()

object NightScores {

    /**
     * Each night's score, by the morning it ended: the one the user entered from Google Health,
     * or else the app's estimate ([SleepScore], fitted to Google's own scores). Nights without
     * stages and without an entered score get none, as in Google Health.
     */
    fun of(nights: List<SleepNight>, entries: Map<LocalDate, ScoreEntry>, zone: ZoneId = ZoneId.systemDefault()): Map<LocalDate, NightScore> =
        nights.mapNotNull { night ->
            val date = night.wakeDate(zone)
            val score = entries[date]?.let { NightScore(it.score, fromGoogle = true) }
                ?: SleepScore.estimate(night)?.let { NightScore(it, fromGoogle = false) }
            score?.let { date to it }
        }.toMap()
}
