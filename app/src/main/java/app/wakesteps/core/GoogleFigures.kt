package app.wakesteps.core

import java.time.Duration
import java.time.LocalDate

/** Google Health's own sleep-quality figures for a night, as its app shows them. */
data class GoogleFigures(
    val timeToSound: Duration,
    val sound: Duration,
    val restlessness: Duration,
    val interruptions: Duration,
) {
    companion object {
        private fun of(timeToSound: Long, sound: Long, restlessness: Long, interruptions: Long) = GoogleFigures(
            Duration.ofMinutes(timeToSound), Duration.ofMinutes(sound), Duration.ofMinutes(restlessness), Duration.ofMinutes(interruptions),
        )

        /**
         * The figures the user sent over from Google Health, by the day each sleep ended, as
         * Google Health dates it (checked against each sleep's start and end times when sent):
         * shown as they are for those nights, and what the app's sound sleep is tuned to match.
         * Nights the band didn't record whole (Nov 8: its battery ran out) are left out.
         */
        val KNOWN: Map<LocalDate, GoogleFigures> = mapOf(
            // Sent Dec 1, as Google Health's sleep page has them (read off by its Coach, twice).
            LocalDate.of(2026, 12, 1) to of(18, 170, 37, 60),
            LocalDate.of(2026, 11, 30) to of(19, 148, 32, 5),
            LocalDate.of(2026, 11, 29) to of(20, 164, 29, 32),
            LocalDate.of(2026, 11, 27) to of(17, 162, 27, 0),
            LocalDate.of(2026, 11, 26) to of(15, 128, 33, 44),
            LocalDate.of(2026, 11, 25) to of(15, 166, 16, 6),
            LocalDate.of(2026, 11, 24) to of(11, 131, 15, 0),
            LocalDate.of(2026, 11, 23) to of(12, 174, 35, 17),
            LocalDate.of(2026, 11, 22) to of(20, 115, 21, 48),
            LocalDate.of(2026, 11, 18) to of(18, 198, 22, 72),
            LocalDate.of(2026, 11, 17) to of(19, 111, 14, 6),
            // Sent Nov 16: 2:28 to 10:28 AM that morning, and Nov 10 from 8:32 AM to 5:05 PM.
            LocalDate.of(2026, 11, 16) to of(12, 153, 28, 5),
            LocalDate.of(2026, 11, 10) to of(16, 181, 27, 6),
            // Nov 9 as Google Health's sleep page shows it (its Coach had 10 minutes to sound sleep).
            LocalDate.of(2026, 11, 9) to of(35, 164, 24, 0),
            LocalDate.of(2026, 11, 6) to of(15, 168, 27, 0),
            LocalDate.of(2026, 11, 4) to of(18, 151, 14, 0),
            LocalDate.of(2026, 11, 3) to of(26, 127, 22, 5),
            LocalDate.of(2026, 11, 2) to of(23, 194, 35, 0),
            LocalDate.of(2026, 10, 20) to of(27, 106, 22, 0),
            LocalDate.of(2026, 11, 1) to of(13, 144, 33, 15),
            LocalDate.of(2026, 10, 30) to of(17, 68, 14, 0),
            LocalDate.of(2026, 10, 29) to of(21, 166, 24, 7),
            LocalDate.of(2026, 10, 28) to of(18, 184, 22, 9),
            LocalDate.of(2026, 10, 27) to of(19, 102, 19, 0),
            LocalDate.of(2026, 10, 26) to of(20, 160, 22, 0),
            LocalDate.of(2026, 10, 25) to of(31, 160, 16, 7),
            LocalDate.of(2026, 10, 23) to of(30, 180, 26, 10),
            LocalDate.of(2026, 10, 22) to of(16, 166, 25, 0),
            LocalDate.of(2026, 10, 21) to of(6, 202, 34, 24),
            LocalDate.of(2026, 10, 19) to of(24, 164, 20, 11),
            LocalDate.of(2026, 10, 18) to of(8, 148, 35, 10),
            LocalDate.of(2026, 10, 15) to of(19, 103, 14, 9),
            LocalDate.of(2026, 10, 14) to of(45, 201, 31, 5),
            LocalDate.of(2026, 10, 13) to of(25, 79, 9, 0),
            LocalDate.of(2026, 10, 12) to of(17, 144, 19, 13),
            LocalDate.of(2026, 10, 11) to of(13, 119, 26, 18),
            LocalDate.of(2026, 10, 9) to of(12, 170, 25, 5),
            LocalDate.of(2026, 9, 18) to of(14, 146, 12, 6),
            LocalDate.of(2026, 9, 17) to of(13, 130, 11, 9),
            LocalDate.of(2026, 9, 16) to of(20, 158, 12, 0),
            LocalDate.of(2026, 9, 15) to of(24, 118, 12, 0),
            LocalDate.of(2026, 9, 14) to of(16, 137, 52, 22),
        )
    }
}
