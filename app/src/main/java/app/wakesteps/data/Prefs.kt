package app.wakesteps.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.wakesteps.core.DayRules
import app.wakesteps.core.Overrides
import app.wakesteps.core.Place
import app.wakesteps.core.PlaceFix
import app.wakesteps.core.SleepSpan
import app.wakesteps.core.StartReason
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import app.wakesteps.core.SoundRules
import app.wakesteps.core.SoundSleep
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

private val Context.dataStore by preferencesDataStore(name = "wakesteps")

enum class CalorieMode { TOTAL, ACTIVE }
enum class DistanceUnit { AUTO, KILOMETERS, MILES }

/** How the goal ring fills up to the goal. Past it, it's gold in every style. */
enum class WidgetStyle {
    /** The wallpaper's bright tone, even. */
    SOFT,
    /** The wallpaper's bright tone, faint at the start and fading in toward the tip. */
    FADE,
    /** Aqua to blue, with coral calories and sky-blue distance. */
    VIVID,
    /** Steel to bright platinum: silver until the goal, then gold. */
    PLATINUM,
    /** Deep violet to orchid. */
    AMETHYST,
    /** Raspberry to blush. */
    ROSE,
    /** Emerald to soft mint. */
    EMERALD,
}

/**
 * Only [goal], [widgetStyle], [googleHealth], [restlessAsAwake], [hebrewCalendar] and [everyMinute] are chosen in the app. Everything else is
 * tuned in code (the user asks for changes rather than fiddling with settings), so those values are never read
 * from storage.
 */
data class AppSettings(
    val goal: Int = 10_000,
    val widgetStyle: WidgetStyle = WidgetStyle.SOFT,
    /** Read activity and sleep from Google Health (falling back to Health Connect when it can't). */
    val googleHealth: Boolean = false,
    /** Count restless moments as awake, rather than as their own category (which counts as asleep, like Google). */
    val restlessAsAwake: Boolean = false,
    /** History's month calendar in Hebrew months rather than everyday ones. */
    val hebrewCalendar: Boolean = false,
    /** A day's steps opened up show every minute however far out, rather than grouped into bars. */
    val everyMinute: Boolean = false,
    /** Sleep mostly during the user's night counts (starts a new day) from this long. */
    val minNightSleepMinutes: Int = 60,
    /** Sleep mostly during the day is a nap unless it's at least this long. */
    val minDaySleepMinutes: Int = 300,
    val fallbackMinuteOfDay: Int = 5 * 60,
    /** Package whose data to use, or null for all sources (Health Connect's priority order). */
    val sourcePackage: String? = null,
    /** Refresh the widget as soon as the screen turns on, then watch for new data while it's on. */
    val liveMode: Boolean = true,
    val calorieMode: CalorieMode = CalorieMode.TOTAL,
    val distanceUnit: DistanceUnit = DistanceUnit.AUTO,
) {
    val fallbackTime: LocalTime get() = LocalTime.of(fallbackMinuteOfDay / 60, fallbackMinuteOfDay % 60)

    fun rules() = DayRules(
        minNightSleep = Duration.ofMinutes(minNightSleepMinutes.toLong()),
        minDaySleep = Duration.ofMinutes(minDaySleepMinutes.toLong()),
        fallbackTime = fallbackTime,
    )
}

/** Totals for one awake day. Calories/distance are null when access wasn't granted. */
data class DayTotals(
    val steps: Long,
    val calories: Double?,
    val distanceMeters: Double?,
)

/** Last computed result, shared between the app and the widget. */
data class Snapshot(
    val totals: DayTotals,
    val dayStart: Instant,
    val startReason: StartReason,
    val asleep: Boolean,
    val updatedAt: Instant,
    /** End time of the newest step record, i.e. how fresh the tracker's sync is. */
    val latestDataAt: Instant?,
    val error: String?,
)

/**
 * A night's sound sleep as worked out from heart rate; [settled] once all its heart rate has
 * surely arrived (it's never read again), and how many heart [samples] it came from (null if kept
 * before 1.19.3).
 */
data class KeptSound(val sound: SoundSleep, val settled: Boolean, val samples: Int? = null) {
    /**
     * Whether [samples] heart readings are more than this came from: the band has sent more of
     * the night, so it's worked out again. With nothing new, the figure (and the score) stays put.
     */
    fun outdatedBy(samples: Int): Boolean = this.samples == null || samples > this.samples
}

/** A sleep score read off the Google Health app for the night ending on [date], and the app's estimate for it. */
data class ScoreEntry(val date: LocalDate, val score: Int, val estimate: Int?)

/**
 * The scores the user read off the Google Health app and sent over (Oct 19, 2026), so the
 * estimates start out calibrated. Each is added once; anything entered in the app wins.
 */
private val SEED_SCORES = mapOf(
    LocalDate.of(2026, 10, 18) to 71,
    LocalDate.of(2026, 10, 15) to 52,
    LocalDate.of(2026, 10, 14) to 89,
    LocalDate.of(2026, 10, 13) to 47,
    // The second batch.
    LocalDate.of(2026, 10, 12) to 61,
    LocalDate.of(2026, 10, 11) to 60,
    LocalDate.of(2026, 10, 9) to 85,
    LocalDate.of(2026, 9, 18) to 75,
    LocalDate.of(2026, 9, 17) to 83,
    LocalDate.of(2026, 9, 16) to 84,
    LocalDate.of(2026, 9, 15) to 66,
    LocalDate.of(2026, 9, 14) to 77,
    // The third, from Google Health's Coach.
    LocalDate.of(2026, 10, 19) to 72,
    // The fourth, from the Coach on Nov 1.
    LocalDate.of(2026, 11, 1) to 78,
    LocalDate.of(2026, 10, 30) to 56,
    LocalDate.of(2026, 10, 29) to 84,
    LocalDate.of(2026, 10, 28) to 83,
    LocalDate.of(2026, 10, 27) to 70,
    LocalDate.of(2026, 10, 26) to 81,
    LocalDate.of(2026, 10, 25) to 74,
    LocalDate.of(2026, 10, 23) to 86,
    LocalDate.of(2026, 10, 22) to 82,
    LocalDate.of(2026, 10, 21) to 83,
    // The fifth, from Google Health on Nov 10, each matched by its start and end times.
    LocalDate.of(2026, 11, 9) to 84,
    LocalDate.of(2026, 11, 6) to 87,
    LocalDate.of(2026, 11, 4) to 78,
    LocalDate.of(2026, 11, 3) to 73,
    LocalDate.of(2026, 11, 2) to 89,
    LocalDate.of(2026, 10, 20) to 66,
    // The sixth, on Nov 16: Nov 16 from 2:28 to 10:28 AM, and Nov 10 from 8:32 AM to 5:05 PM.
    LocalDate.of(2026, 11, 16) to 82,
    LocalDate.of(2026, 11, 10) to 84,
    // The seventh, on Dec 1, as Google Health's sleep page has them (its Coach read them off twice,
    // checked against four screenshots). Not Nov 19 (Google scored half the night the user joined)
    // or Nov 20 (someone else's sleep).
    LocalDate.of(2026, 11, 17) to 60,
    LocalDate.of(2026, 11, 18) to 78,
    LocalDate.of(2026, 11, 22) to 70,
    LocalDate.of(2026, 11, 23) to 82,
    LocalDate.of(2026, 11, 24) to 68,
    LocalDate.of(2026, 11, 25) to 74,
    LocalDate.of(2026, 11, 26) to 68,
    LocalDate.of(2026, 11, 27) to 85,
    LocalDate.of(2026, 11, 29) to 85,
    LocalDate.of(2026, 11, 30) to 82,
    LocalDate.of(2026, 12, 1) to 74,
)

/** Nights the user asked to be taken down, by the morning they ended: Nov 8, 2026 (the band's battery ran out). */
private val REMOVED_NIGHTS = setOf(LocalDate.of(2026, 11, 8))

/**
 * Corrections to which sleep is the user's, as stored overrides (see [Overrides]), each a stretch
 * of time: "<kind>|<from s>|<to s>".
 * - Thu Nov 19: Wednesday night's sleep, 8:32 PM to 1:21 AM, and the one from 7:28 AM to 12:15 PM
 *   are one night, awake from 1:21 to 7:28 AM between them (Google lists both on Nov 19, the day
 *   each ended). Google only scored the second, so its 49 isn't used; the night has the app's own score.
 * - Fri Nov 20: the sleep from 3:59 to 8:24 AM was someone else's.
 */
internal val SEED_CORRECTIONS = setOf(
    correction("J", "2026-11-19T06:21:00Z", "2026-11-19T12:28:00Z"),
    correction("I", "2026-11-20T08:59:00Z", "2026-11-20T13:24:00Z"),
)

/**
 * What 1.20.2 put in for the same two, as single moments. Its join was on the wrong side of
 * Nov 19 (Thursday afternoon), and with Friday morning's sleep gone it joined Thursday morning's
 * sleep to Sunday's. Taken out again.
 */
internal val RETIRED_CORRECTIONS = setOf(
    "J|${Instant.parse("2026-11-19T21:00:00Z").epochSecond}",
    "I|${Instant.parse("2026-11-20T11:00:00Z").epochSecond}",
)

private fun correction(kind: String, from: String, to: String) =
    "$kind|${Instant.parse(from).epochSecond}|${Instant.parse(to).epochSecond}"

/** The stored calls and corrections, as [Overrides]. */
internal fun parseOverrides(entries: Set<String>): Overrides {
    val calls = mutableMapOf<Instant, Boolean>()
    val skipped = mutableSetOf<Instant>()
    val manual = mutableSetOf<Instant>()
    val ignored = mutableListOf<ClosedRange<Instant>>()
    val joins = mutableListOf<ClosedRange<Instant>>()
    for (e in entries) {
        val parts = e.split('|')
        val at = parts.getOrNull(1)?.toLongOrNull()?.let(Instant::ofEpochSecond) ?: continue
        val until = parts.getOrNull(2)?.toLongOrNull()?.let(Instant::ofEpochSecond)?.takeIf { it >= at }
        when (parts[0]) {
            "S" -> calls[at] = parts.getOrNull(2) == "1"
            "R" -> skipped += at
            "M" -> manual += at
            "I" -> if (until != null) ignored += at..until
            "J" -> if (until != null) joins += at..until
        }
    }
    return Overrides(calls, skipped, manual, ignored.sortedBy { it.start }, joins.sortedBy { it.start })
}

/** The first batch, which 1.12 marked as added with a single flag. */
private val FIRST_SEEDS = SEED_SCORES.keys.take(4).toSet()

/**
 * [entries] with each sent-over score not added before, and the dates added so far; null when
 * there's nothing new. A score already entered for a date stays. [added] is null until dates were
 * tracked, when [firstBatchAdded] says whether 1.12 added the first batch.
 */
internal fun withSeedScores(
    entries: Map<LocalDate, ScoreEntry>,
    added: Set<LocalDate>?,
    firstBatchAdded: Boolean,
): Pair<Map<LocalDate, ScoreEntry>, Set<LocalDate>>? {
    val done = added ?: if (firstBatchAdded) FIRST_SEEDS else emptySet()
    val fresh = SEED_SCORES.filterKeys { it !in done }
    if (fresh.isEmpty()) return null
    val out = entries.toMutableMap()
    for ((date, score) in fresh) if (date !in out) out[date] = ScoreEntry(date, score, null)
    return out to done + fresh.keys
}

/** New tracker data was found: seen at [seenAt], covering steps up to [dataUpTo]. */
data class SyncEvent(val seenAt: Instant, val dataUpTo: Instant, val stepsDelta: Long)

private const val SYNC_LOG_SIZE = 60

/** Places kept, for working out where each Shabbos was. */
private const val PLACES_KEPT = 40

/** A place found this close to the last one is the same place. */
private const val SAME_PLACE_KM = 15.0

/** Kilometres between two places, as the crow flies. */
internal fun distanceKm(a: Place, b: Place): Double {
    val la1 = Math.toRadians(a.latitude)
    val la2 = Math.toRadians(b.latitude)
    val dLa = la2 - la1
    val dLo = Math.toRadians(b.longitude - a.longitude)
    val h = Math.sin(dLa / 2).let { it * it } + Math.cos(la1) * Math.cos(la2) * Math.sin(dLo / 2).let { it * it }
    return 2 * 6371.0 * Math.asin(Math.sqrt(h).coerceAtMost(1.0))
}

/**
 * [fixes] (newest first) with [fix] noted: a new place goes first, but the same place as the
 * newest (within 15 km) doesn't, so each entry says where the user got to and when; the same
 * place can fill in a name the newest lacked.
 */
internal fun withPlace(fixes: List<PlaceFix>, fix: PlaceFix): List<PlaceFix> {
    val newest = fixes.firstOrNull()
    if (newest != null && distanceKm(newest.place, fix.place) < SAME_PLACE_KM) {
        if (newest.place.name != null || fix.place.name == null) return fixes
        return listOf(newest.copy(place = newest.place.copy(name = fix.place.name))) + fixes.drop(1)
    }
    return (listOf(fix) + fixes).take(PLACES_KEPT)
}

private fun parsePlaces(text: String): List<PlaceFix> = text.lineSequence().mapNotNull { line ->
    val f = line.split('|')
    val at = f.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
    val lat = f.getOrNull(1)?.toDoubleOrNull() ?: return@mapNotNull null
    val lon = f.getOrNull(2)?.toDoubleOrNull() ?: return@mapNotNull null
    val zone = f.getOrNull(3)?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: return@mapNotNull null
    PlaceFix(Instant.ofEpochSecond(at), Place(lat, lon, zone, f.getOrNull(4)?.takeIf { it.isNotBlank() }))
}.toList()

private fun formatPlaces(fixes: List<PlaceFix>): String = fixes.joinToString("\n") { (at, p) ->
    val name = p.name.orEmpty().replace('|', ' ').replace('\n', ' ')
    "${at.epochSecond}|${p.latitude}|${p.longitude}|${p.zone.id}|$name"
}

class Prefs(private val context: Context) {
    private object K {
        val goal = intPreferencesKey("goal")
        val widgetStyle = stringPreferencesKey("widget_style")
        val googleHealth = booleanPreferencesKey("google_health")
        val restlessAsAwake = booleanPreferencesKey("restless_as_awake")
        val hebrewCalendar = booleanPreferencesKey("hebrew_calendar")
        val everyMinute = booleanPreferencesKey("steps_every_minute")
        val googleHealthError = stringPreferencesKey("google_health_error")
        /** The user said no to the phone's step counter, so stop offering it. */
        val liveStepsDeclined = booleanPreferencesKey("live_steps_declined")

        val snapSteps = longPreferencesKey("snap_steps")
        val snapCalories = doublePreferencesKey("snap_calories")
        val snapDistance = doublePreferencesKey("snap_distance")
        val snapStart = longPreferencesKey("snap_start")
        val snapReason = stringPreferencesKey("snap_reason")
        val snapAsleep = booleanPreferencesKey("snap_asleep")
        val snapUpdated = longPreferencesKey("snap_updated")
        val snapLatest = longPreferencesKey("snap_latest")
        val snapError = stringPreferencesKey("snap_error")

        /** Entries: "S|<epochSec>|1" main sleep, "S|<epochSec>|0" nap, "R|<epochSec>" skipped reset,
         *  "M|<epochSec>" manual day start. */
        val overrides = stringSetPreferencesKey("overrides")

        /** Newline-separated "<seenAtEpochSec>|<dataUpToEpochSec>|<stepsDelta>", newest first. */
        val syncLog = stringPreferencesKey("sync_log")

        /** Newline-separated "<wake date>|<score>|<estimate or empty>". */
        val sleepScores = stringPreferencesKey("sleep_scores")
        /** 1.12 only: the first batch of scores was added. */
        val scoresSeeded = booleanPreferencesKey("sleep_scores_seeded")
        /** Comma-separated dates whose sent-over score has been added, so each is added only once. */
        val seededScoreDates = stringPreferencesKey("sleep_scores_seeded_dates")
        /** Comma-separated mornings of nights left out (the band didn't record them whole). */
        val removedNights = stringPreferencesKey("removed_nights")
        /** Comma-separated mornings of [REMOVED_NIGHTS] already left out, so one brought back stays back. */
        val removedSeeded = stringPreferencesKey("removed_nights_seeded")
        /** Which of [SEED_CORRECTIONS] are already in the overrides. */
        val correctionsSeeded = stringSetPreferencesKey("corrections_seeded")

        /** Which way of estimating the kept estimates came from (SleepScore.MODEL). */
        val scoreModel = intPreferencesKey("sleep_score_model")

        /** Newline-separated "<night start s>|<night end s>|<sound min>|<time to sound min or empty>|<1 if settled>|<heart samples>". */
        val soundSleeps = stringPreferencesKey("sound_sleeps")

        /** The sound-sleep rules learnt from Google's figures: "<offset>|<steady>|<stretch>|<1 if capped>|<which nights>". */
        val soundRules = stringPreferencesKey("sound_rules")

        /** Where the phone found the user, newest first: newline-separated "<epochSec>|<lat>|<lon>|<zone>|<name>". */
        val places = stringPreferencesKey("places")
        /** When the phone was last asked where the user is (epoch seconds). */
        val placeCheckedAt = longPreferencesKey("place_checked_at")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { it.toSettings() }

    val snapshot: Flow<Snapshot?> = context.dataStore.data.map { it.toSnapshot() }

    val overrides: Flow<Overrides> = context.dataStore.data.map { parseOverrides(it[K.overrides].orEmpty()) }

    /** Each time new tracker data showed up in Health Connect, newest first. */
    val syncLog: Flow<List<SyncEvent>> = context.dataStore.data.map { p ->
        p[K.syncLog].orEmpty().lineSequence().mapNotNull { line ->
            val parts = line.split('|')
            val seen = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
            val upTo = parts.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
            SyncEvent(Instant.ofEpochSecond(seen), Instant.ofEpochSecond(upTo), parts.getOrNull(2)?.toLongOrNull() ?: 0)
        }.toList()
    }

    suspend fun logSync(event: SyncEvent) {
        context.dataStore.edit { p ->
            val line = "${event.seenAt.epochSecond}|${event.dataUpTo.epochSecond}|${event.stepsDelta}"
            p[K.syncLog] = (listOf(line) + p[K.syncLog].orEmpty().lines().filter { it.isNotBlank() })
                .take(SYNC_LOG_SIZE)
                .joinToString("\n")
        }
    }

    suspend fun currentSettings(): AppSettings = settings.first()

    /** The sync log as it stands now (for diagnostics). */
    suspend fun syncLogNow(): List<SyncEvent> = syncLog.first()

    /** Why the last Google Health read failed, or null if it worked. */
    val googleHealthError: Flow<String?> = context.dataStore.data.map { it[K.googleHealthError] }

    /** The recorded Google Health error as it stands now (for diagnostics). */
    suspend fun googleHealthErrorNow(): String? = googleHealthError.first()

    /** Sleep scores from the Google Health app, by the date of the morning the night ended. */
    val sleepScores: Flow<Map<LocalDate, ScoreEntry>> = context.dataStore.data.map { p -> parseScores(p[K.sleepScores]) }

    /** Saves (or with a null [score], removes) the Google Health score for the night ending on [date]. */
    suspend fun setSleepScore(date: LocalDate, score: Int?, estimate: Int?) = editScores { entries ->
        if (score == null) entries.remove(date) else entries[date] = ScoreEntry(date, score, estimate)
    }

    /**
     * Keeps the app's latest estimate next to each entered score, so the learning outlives the
     * nights shown (and follows any change in how nights are estimated while they're shown).
     */
    suspend fun noteEstimates(estimates: Map<LocalDate, Int>) = editScores { entries ->
        for ((date, estimate) in estimates) entries[date]?.takeIf { it.estimate != estimate }?.let { entries[date] = it.copy(estimate = estimate) }
    }

    /** Drops the kept estimates if they came from another way of estimating ([model]), to be worked out again. */
    suspend fun forgetEstimatesUnless(model: Int) {
        context.dataStore.edit { p ->
            if (p[K.scoreModel] == model) return@edit
            p[K.sleepScores] = formatScores(parseScores(p[K.sleepScores]).mapValues { it.value.copy(estimate = null) })
            p[K.scoreModel] = model
        }
    }

    /** Adds each score the user sent over, once. */
    /** Nights left out of the app, by the morning they ended. */
    val removedNights: Flow<Set<LocalDate>> = context.dataStore.data.map { parseDates(it[K.removedNights]) }

    /** Leaves out (or brings back) the night that ended on [date]. */
    suspend fun setNightRemoved(date: LocalDate, removed: Boolean) {
        context.dataStore.edit { p ->
            val dates = parseDates(p[K.removedNights])
            p[K.removedNights] = (if (removed) dates + date else dates - date).sorted().joinToString(",")
        }
    }

    /** Leaves out the nights the user asked to be taken down ([REMOVED_NIGHTS]), once each. */
    suspend fun seedRemovedNights() {
        context.dataStore.edit { p ->
            val done = parseDates(p[K.removedSeeded])
            val fresh = REMOVED_NIGHTS - done
            if (fresh.isEmpty()) return@edit
            p[K.removedNights] = (parseDates(p[K.removedNights]) + fresh).sorted().joinToString(",")
            p[K.removedSeeded] = (done + fresh).sorted().joinToString(",")
        }
    }

    private fun parseDates(text: String?): Set<LocalDate> =
        text.orEmpty().split(',').mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.toSet()

    suspend fun seedSleepScores() {
        context.dataStore.edit { p ->
            val added = p[K.seededScoreDates]?.split(',')?.mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }?.toSet()
            val (entries, dates) = withSeedScores(parseScores(p[K.sleepScores]), added, p[K.scoresSeeded] == true) ?: return@edit
            p[K.sleepScores] = formatScores(entries)
            p[K.seededScoreDates] = dates.sorted().joinToString(",")
        }
    }

    /** Where the phone has found the user over time, newest first: for timing each Shabbos. */
    val places: Flow<List<PlaceFix>> = context.dataStore.data.map { parsePlaces(it[K.places].orEmpty()) }

    /** When the phone was last asked where the user is. */
    val placeCheckedAt: Flow<Instant?> = context.dataStore.data.map { p -> p[K.placeCheckedAt]?.let(Instant::ofEpochSecond) }

    suspend fun currentPlaces(): List<PlaceFix> = places.first()

    suspend fun lastPlaceCheck(): Instant? = placeCheckedAt.first()

    /** Notes where the phone found the user ([withPlace]), and that it looked. */
    suspend fun notePlace(fix: PlaceFix) {
        context.dataStore.edit { p ->
            p[K.places] = formatPlaces(withPlace(parsePlaces(p[K.places].orEmpty()), fix))
            p[K.placeCheckedAt] = fix.at.epochSecond
        }
    }

    /**
     * The sound-sleep rules learnt from the nights in [signature], if they've been learnt; with a
     * null [signature], whichever were learnt last.
     */
    suspend fun soundRules(signature: String?): SoundRules? {
        val f = context.dataStore.data.first()[K.soundRules]?.split('|') ?: return null
        if (signature != null && f.getOrNull(4) != signature) return null
        return runCatching { SoundRules(f[0].toDouble(), f[1].toDouble(), f[2].toInt(), f[3] == "1") }.getOrNull()
    }

    /** Keeps newly learnt rules, and forgets the nights worked out by the old ones, to be worked out again. */
    suspend fun keepSoundRules(rules: SoundRules, signature: String) {
        context.dataStore.edit { p ->
            p[K.soundRules] = "${rules.lowOffset}|${rules.steadyBpm}|${rules.minStretch}|${if (rules.capAtMiddle) 1 else 0}|$signature"
            p.remove(K.soundSleeps)
        }
    }

    /** Sound sleep already worked out, by night (its start and end). */
    suspend fun soundSleeps(): Map<Pair<Instant, Instant>, KeptSound> = parseSounds(context.dataStore.data.first()[K.soundSleeps])

    suspend fun keepSoundSleeps(fresh: Map<Pair<Instant, Instant>, KeptSound>) {
        context.dataStore.edit { p ->
            val all = parseSounds(p[K.soundSleeps]) + fresh
            p[K.soundSleeps] = all.entries.sortedByDescending { it.key.first }.take(120).joinToString("\n") { (night, kept) ->
                val (start, end) = night
                "${start.epochSecond}|${end.epochSecond}|${kept.sound.total.toMinutes()}|${kept.sound.timeTo?.toMinutes() ?: ""}|${if (kept.settled) 1 else 0}|${kept.samples ?: ""}"
            }
        }
    }

    private fun parseSounds(text: String?): Map<Pair<Instant, Instant>, KeptSound> = text.orEmpty().lineSequence().mapNotNull { line ->
        val f = line.split('|')
        val start = f.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
        val end = f.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
        val total = f.getOrNull(2)?.toLongOrNull() ?: return@mapNotNull null
        val sound = SoundSleep(Duration.ofMinutes(total), f.getOrNull(3)?.toLongOrNull()?.let(Duration::ofMinutes))
        (Instant.ofEpochSecond(start) to Instant.ofEpochSecond(end)) to KeptSound(sound, f.getOrNull(4) == "1", f.getOrNull(5)?.toIntOrNull())
    }.toMap()

    private suspend fun editScores(change: (MutableMap<LocalDate, ScoreEntry>) -> Unit) {
        context.dataStore.edit { p ->
            val entries = parseScores(p[K.sleepScores]).toMutableMap()
            change(entries)
            p[K.sleepScores] = formatScores(entries)
        }
    }

    private fun parseScores(text: String?): Map<LocalDate, ScoreEntry> = text.orEmpty().lineSequence().mapNotNull { line ->
        val parts = line.split('|')
        val date = parts.getOrNull(0)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return@mapNotNull null
        val score = parts.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
        date to ScoreEntry(date, score, parts.getOrNull(2)?.toIntOrNull())
    }.toMap()

    private fun formatScores(entries: Map<LocalDate, ScoreEntry>): String =
        entries.values.sortedByDescending { it.date }.take(400).joinToString("\n") { "${it.date}|${it.score}|${it.estimate ?: ""}" }

    suspend fun liveStepsDeclined(): Boolean = context.dataStore.data.first()[K.liveStepsDeclined] ?: false

    suspend fun declineLiveSteps() {
        context.dataStore.edit { it[K.liveStepsDeclined] = true }
    }

    suspend fun setGoogleHealthError(message: String?) {
        context.dataStore.edit { p -> if (message == null) p.remove(K.googleHealthError) else p[K.googleHealthError] = message }
    }

    /** The user's calls, with the corrections they sent over ([SEED_CORRECTIONS]) put in first. */
    suspend fun currentOverrides(): Overrides {
        seedCorrections()
        return overrides.first()
    }

    /**
     * Adds each of [SEED_CORRECTIONS] once (one taken back later isn't put in again) and takes out
     * [RETIRED_CORRECTIONS].
     */
    private suspend fun seedCorrections() {
        val now = context.dataStore.data.first()
        val due = (SEED_CORRECTIONS - now[K.correctionsSeeded].orEmpty()).isNotEmpty() ||
            now[K.overrides].orEmpty().any { it in RETIRED_CORRECTIONS }
        if (!due) return
        context.dataStore.edit { p ->
            val done = p[K.correctionsSeeded].orEmpty()
            val fresh = SEED_CORRECTIONS - done
            p[K.overrides] = p[K.overrides].orEmpty() - RETIRED_CORRECTIONS + fresh
            p[K.correctionsSeeded] = done - RETIRED_CORRECTIONS + fresh
        }
    }

    /** Rule a sleep main (true) or a nap (false), replacing any earlier call on it. */
    suspend fun setSleepCall(span: SleepSpan, main: Boolean) = editOverrides { entries ->
        entries.removeAll { it.startsWith("S|") && epoch(it) in span.start.epochSecond..span.end.epochSecond }
        val mid = span.start.plus(Duration.between(span.start, span.end).dividedBy(2))
        entries += "S|${mid.epochSecond}|${if (main) 1 else 0}"
    }

    suspend fun clearSleepCall(span: SleepSpan) = editOverrides { entries ->
        entries.removeAll { it.startsWith("S|") && epoch(it) in span.start.epochSecond..span.end.epochSecond }
    }

    suspend fun setResetSkipped(at: Instant, skipped: Boolean) = editOverrides { entries ->
        if (skipped) entries += "R|${at.epochSecond}" else entries -= "R|${at.epochSecond}"
    }

    suspend fun setManualStart(at: Instant, present: Boolean) = editOverrides { entries ->
        if (present) entries += "M|${at.epochSecond}" else entries -= "M|${at.epochSecond}"
    }

    /**
     * Drops every call the user made between [from] and [to] (inclusive). Which sleeps are theirs
     * and which are one ([Overrides.ignoredSleeps], [Overrides.joins]) stay.
     */
    suspend fun clearOverrides(from: Instant, to: Instant) = editOverrides { entries ->
        entries.removeAll { !it.isCorrection() && epoch(it) in from.epochSecond..to.epochSecond }
    }

    private suspend fun editOverrides(change: (MutableSet<String>) -> Unit) {
        context.dataStore.edit { p ->
            val entries = p[K.overrides].orEmpty().toMutableSet()
            change(entries)
            // Keep a couple of months of calls; older days are only totals. Corrections to which
            // sleep is whose are kept, since the month calendar goes back further.
            val cutoff = Instant.now().minus(Duration.ofDays(60)).epochSecond
            entries.removeAll { !it.isCorrection() && epoch(it) < cutoff }
            p[K.overrides] = entries
        }
    }

    private fun String.isCorrection(): Boolean = startsWith("I|") || startsWith("J|")

    private fun epoch(entry: String): Long = entry.split('|').getOrNull(1)?.toLongOrNull() ?: 0

    suspend fun currentSnapshot(): Snapshot? = snapshot.first()

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.dataStore.edit { p ->
            val s = transform(p.toSettings())
            p[K.goal] = s.goal
            p[K.widgetStyle] = s.widgetStyle.name
            p[K.googleHealth] = s.googleHealth
            p[K.restlessAsAwake] = s.restlessAsAwake
            p[K.hebrewCalendar] = s.hebrewCalendar
            p[K.everyMinute] = s.everyMinute
        }
    }

    suspend fun saveSnapshot(s: Snapshot) {
        context.dataStore.edit { p ->
            p[K.snapSteps] = s.totals.steps
            p.putOrRemove(K.snapCalories, s.totals.calories)
            p.putOrRemove(K.snapDistance, s.totals.distanceMeters)
            p[K.snapStart] = s.dayStart.toEpochMilli()
            p[K.snapReason] = s.startReason.name
            p[K.snapAsleep] = s.asleep
            p[K.snapUpdated] = s.updatedAt.toEpochMilli()
            p.putOrRemove(K.snapLatest, s.latestDataAt?.toEpochMilli())
            p.putOrRemove(K.snapError, s.error)
        }
    }

    /** Records a failed refresh without throwing away the last good numbers. */
    suspend fun saveError(message: String) {
        context.dataStore.edit { p -> p[K.snapError] = message }
    }

    private fun <T> androidx.datastore.preferences.core.MutablePreferences.putOrRemove(
        key: Preferences.Key<T>,
        value: T?,
    ) {
        if (value == null) remove(key) else set(key, value)
    }

    private fun Preferences.toSettings(): AppSettings = AppSettings(
        goal = this[K.goal] ?: AppSettings().goal,
        widgetStyle = enumOr(this[K.widgetStyle], AppSettings().widgetStyle),
        googleHealth = this[K.googleHealth] ?: false,
        restlessAsAwake = this[K.restlessAsAwake] ?: false,
        hebrewCalendar = this[K.hebrewCalendar] ?: false,
        everyMinute = this[K.everyMinute] ?: false,
    )

    private fun Preferences.toSnapshot(): Snapshot? {
        val start = this[K.snapStart] ?: return null
        return Snapshot(
            totals = DayTotals(
                steps = this[K.snapSteps] ?: 0,
                calories = this[K.snapCalories],
                distanceMeters = this[K.snapDistance],
            ),
            dayStart = Instant.ofEpochMilli(start),
            startReason = enumOr(this[K.snapReason], StartReason.WOKE_UP),
            asleep = this[K.snapAsleep] ?: false,
            updatedAt = Instant.ofEpochMilli(this[K.snapUpdated] ?: start),
            latestDataAt = this[K.snapLatest]?.let(Instant::ofEpochMilli),
            error = this[K.snapError],
        )
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        enumValues<E>().firstOrNull { it.name == name } ?: default
}
