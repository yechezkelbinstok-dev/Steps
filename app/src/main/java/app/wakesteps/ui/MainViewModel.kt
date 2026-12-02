package app.wakesteps.ui

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import androidx.health.connect.client.HealthConnectClient
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.wakesteps.R
import app.wakesteps.app
import app.wakesteps.core.DayWindow
import app.wakesteps.core.Format
import app.wakesteps.core.HeartDay
import app.wakesteps.core.HeartPoint
import app.wakesteps.core.NightScore
import app.wakesteps.core.Overrides
import app.wakesteps.core.PlaceFix
import app.wakesteps.core.RestBlock
import app.wakesteps.core.SleepNight
import app.wakesteps.core.SleepScore
import app.wakesteps.core.SleepSpan
import app.wakesteps.core.SleepStage
import app.wakesteps.core.SoundRules
import app.wakesteps.data.AppRelease
import app.wakesteps.data.AppSettings
import app.wakesteps.data.CalendarDay
import app.wakesteps.data.DaySummary
import app.wakesteps.data.GoogleHealth
import app.wakesteps.data.HealthSource
import app.wakesteps.data.Locator
import app.wakesteps.data.NightScores
import app.wakesteps.data.SyncEvent
import app.wakesteps.data.TodaySummary
import app.wakesteps.data.Updates
import app.wakesteps.data.wakeDate
import app.wakesteps.sync.LiveModeService
import app.wakesteps.widget.WidgetPusher
import com.google.android.gms.auth.api.identity.AuthorizationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth

sealed interface Access {
    data object Checking : Access
    data class Unavailable(val updateRequired: Boolean) : Access
    data object NeedsPermission : Access
    data class Ready(
        val backgroundSupported: Boolean,
        val backgroundGranted: Boolean,
        /** None of calories/distance granted yet (e.g. upgraded from a version without them). */
        val extrasMissing: Boolean,
    ) : Access
}

data class UiState(
    val access: Access = Access.Checking,
    val loading: Boolean = false,
    val today: TodaySummary? = null,
    val history: List<DaySummary> = emptyList(),
    /** Midnight-to-midnight totals, for comparing with the Fitbit / Google app. */
    val calendar: List<CalendarDay> = emptyList(),
    /** The night each day in [history] began with, newest first (days after an all-nighter have none). */
    val nights: List<SleepNight> = emptyList(),
    /** Whether [nights] has been read at least once (until then, the Sleep tab is loading). */
    val nightsLoaded: Boolean = false,
    val error: String? = null,
    /** Offer the phone's step counter: it has one, and the user hasn't answered yet. */
    val liveStepsPrompt: Boolean = false,
    /** Shabbos and Yom Tov from before the oldest day shown to a week ahead, oldest first. */
    val restBlocks: List<RestBlock> = emptyList(),
)

/** How much the app may know where the user is, for Shabbos times. */
enum class LocationAccess { NONE, WHILE_OPEN, ALWAYS }

/** A month's days for its calendar: the awake days that began in it, and its midnight-to-midnight days. */
data class MonthData(val days: List<DaySummary>, val calendar: List<CalendarDay>, val rest: List<RestBlock>)

/** Where updating the app stands. */
sealed interface UpdateState {
    /** Not looked yet (or looking quietly). */
    data object Unknown : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: AppRelease) : UpdateState
    data class Downloading(val release: AppRelease, val progress: Float) : UpdateState
    /** Handed to Android, which asks to confirm (the first time) and then installs it. */
    data class Installing(val release: AppRelease) : UpdateState
    data class Failed(val release: AppRelease?, val message: String) : UpdateState
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application.app
    private val health = app.health

    val settings: StateFlow<AppSettings> =
        app.prefs.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    val overrides: StateFlow<Overrides> =
        app.prefs.overrides.stateIn(viewModelScope, SharingStarted.Eagerly, Overrides.NONE)

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    val syncLog: StateFlow<List<SyncEvent>> =
        app.prefs.syncLog.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Where the phone has found the user, newest first (for Shabbos times). */
    val places: StateFlow<List<PlaceFix>> =
        app.prefs.places.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _locationAccess = MutableStateFlow(locationAccess())
    val locationAccess: StateFlow<LocationAccess> = _locationAccess.asStateFlow()

    private fun locationAccess() = when {
        Locator.allowedInBackground(app) -> LocationAccess.ALWAYS
        Locator.allowed(app) -> LocationAccess.WHILE_OPEN
        else -> LocationAccess.NONE
    }

    private val _months = MutableStateFlow<Map<YearMonth, MonthData>>(emptyMap())

    /** Months read for the calendar so far. */
    val months: StateFlow<Map<YearMonth, MonthData>> = _months.asStateFlow()
    private val monthJobs = mutableMapOf<YearMonth, Job>()

    /**
     * Reads [month]'s days for the calendar, once: the latest two weeks come fresh from History
     * anyway, and older days don't change. If it fails, it's tried again next time it's shown.
     */
    fun loadMonth(month: YearMonth) {
        if (month in _months.value || monthJobs[month]?.isActive == true) return
        if (_state.value.access !is Access.Ready) return
        monthJobs[month] = viewModelScope.launch {
            try {
                val s = settings.value
                val days = app.engine.monthDays(s, month)
                val calendar = app.engine.calendarMonth(s, month)
                val rest = app.engine.restBlocks(month.atDay(1), month.atEndOfMonth())
                _months.update { it + (month to MonthData(days, calendar, rest)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Not kept, so it's read again when the month is next shown.
            }
        }
    }

    private val _update = MutableStateFlow<UpdateState>(UpdateState.Unknown)
    val update: StateFlow<UpdateState> = _update.asStateFlow()
    private var updateCheckedAt: Instant? = null
    /** The user tapped Update but first had to let the app install apps: carry on when they're back. */
    private var updateWaitingForPermission = false
    private var updateJob: Job? = null

    /**
     * Looks for a newer version: quietly when the app opens (at most every 3 hours), or now with
     * [force] (Settings' check), showing that it's looking and if it couldn't.
     */
    fun checkForUpdate(force: Boolean = false) {
        if (updateJob?.isActive == true) return
        val last = updateCheckedAt
        if (!force && last != null && Duration.between(last, Instant.now()) < Duration.ofHours(3)) return
        if (_update.value is UpdateState.Downloading || _update.value is UpdateState.Installing) return
        if (force) _update.value = UpdateState.Checking
        updateJob = viewModelScope.launch {
            val latest = runCatching { Updates.latest() }.getOrNull()
            updateCheckedAt = Instant.now()
            _update.value = when {
                latest == null -> if (force) UpdateState.Failed(null, app.getString(R.string.update_check_failed)) else _update.value.takeUnless { it is UpdateState.Checking } ?: UpdateState.Unknown
                latest.versionCode > Updates.installedCode(app) -> UpdateState.Available(latest)
                else -> UpdateState.UpToDate
            }
        }
    }

    /**
     * Downloads the newer version and hands it to Android to install. Returns false if the app
     * must first be allowed to install apps (the caller opens that page; this carries on after).
     */
    fun startUpdate(): Boolean {
        val release = when (val s = _update.value) {
            is UpdateState.Available -> s.release
            is UpdateState.Failed -> s.release ?: return true
            else -> return true
        }
        if (!Updates.canInstall(app)) {
            updateWaitingForPermission = true
            return false
        }
        updateWaitingForPermission = false
        updateJob?.cancel()
        updateJob = viewModelScope.launch {
            _update.value = UpdateState.Downloading(release, 0f)
            try {
                val apk = Updates.download(app, release) { p -> _update.value = UpdateState.Downloading(release, p) }
                _update.value = UpdateState.Installing(release)
                Updates.install(app, apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _update.value = UpdateState.Failed(release, e.message ?: app.getString(R.string.update_failed))
            }
        }
        return true
    }

    /** Back in the app after letting it install apps: carry on with the update the user asked for. */
    private fun resumeUpdate() {
        if (updateWaitingForPermission && Updates.canInstall(app)) startUpdate()
    }

    /**
     * Android's answer about the install: an intent to show (asking the user to confirm, which
     * the activity starts), or the result.
     */
    fun installStatus(intent: android.content.Intent): android.content.Intent? {
        val release = (_update.value as? UpdateState.Installing)?.release
        return when (intent.getIntExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, -999)) {
            android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION ->
                @Suppress("DEPRECATION") intent.getParcelableExtra(android.content.Intent.EXTRA_INTENT)
            android.content.pm.PackageInstaller.STATUS_SUCCESS -> {
                _update.value = UpdateState.UpToDate
                null
            }
            else -> {
                val message = intent.getStringExtra(android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE)
                _update.value = UpdateState.Failed(release, message ?: app.getString(R.string.update_failed))
                null
            }
        }
    }

    /** After the user answered a location request (or came back from settings): look now if allowed. */
    fun locationAnswered() {
        _locationAccess.value = locationAccess()
        checkPlace(force = true)
    }

    /**
     * Asks the phone where the user is, at most every few hours (or now, with [force]); if they've
     * gone somewhere new, Shabbos times and the days are worked out again.
     */
    private fun checkPlace(force: Boolean = false) {
        _locationAccess.value = locationAccess()
        if (!Locator.allowed(app)) return
        viewModelScope.launch {
            val last = app.prefs.lastPlaceCheck()
            if (!force && last != null && Duration.between(last, Instant.now()) < Duration.ofHours(3)) return@launch
            val before = app.prefs.currentPlaces().firstOrNull()
            if (runCatching { app.engine.notePlace() }.getOrDefault(false) && app.prefs.currentPlaces().firstOrNull() != before) reload()
        }
    }

    /** Each loaded night's sleep score (entered, or estimated), by the morning it ended. */
    val scores: StateFlow<Map<LocalDate, NightScore>> =
        combine(_state.map { it.nights }.distinctUntilChanged(), app.prefs.sleepScores) { nights, entries -> NightScores.of(nights, entries) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Saves the score Google Health gave [night] (or with null, removes it, back to the estimate). */
    fun setScore(night: SleepNight, score: Int?) {
        viewModelScope.launch { app.prefs.setSleepScore(night.wakeDate(), score, SleepScore.estimate(night)) }
    }

    /** Steps the phone counted since the tracker's newest data, shown on top of its total. */
    val liveSteps: StateFlow<Long> =
        combine(app.prefs.snapshot, app.phoneSteps.latest) { snapshot, _ -> app.phoneSteps.extraFor(snapshot) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    private var reloadJob: Job? = null

    init {
        // The live service refreshes the widget in the background; when it finds new data
        // while the app is open, update Today too (without redoing history).
        viewModelScope.launch {
            app.prefs.snapshot
                .map { it?.updatedAt }
                .distinctUntilChanged()
                .drop(1)
                .collect { refreshToday() }
        }
    }

    private fun refreshToday() {
        if (reloadJob?.isActive == true || _state.value.access !is Access.Ready) return
        viewModelScope.launch {
            runCatching { app.engine.today(app.prefs.currentSettings(), includeHourly = true) }
                .onSuccess { today -> _state.update { it.copy(today = today) } }
        }
    }

    /** Whether this run of the app has looked up the older nights that scores were entered for. */

    fun reload() {
        reloadJob?.cancel()
        reloadJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            val access = checkAccess()
            _state.update { it.copy(access = access, liveStepsPrompt = liveStepsPrompt()) }
            if (access !is Access.Ready) {
                _state.update { it.copy(loading = false) }
                return@launch
            }
            val s = showingErrors {
                app.prefs.currentSettings().also {
                    // The system may have killed the live service; we're in the foreground, so restart it.
                    if (it.liveMode) LiveModeService.start(app)
                }
            }
            if (s == null) {
                _state.update { it.copy(loading = false) }
                return@launch
            }
            checkPlace()
            resumeUpdate()
            checkForUpdate()
            launch {
                showingErrors {
                    val date = LocalDate.now()
                    _state.update { it.copy(restBlocks = app.engine.restBlocks(date.minusDays(17), date.plusDays(8))) }
                }
            }
            // Today, the days and the nights load side by side, each showing as soon as it's in. The
            // nights only need the days' sleep, not their steps, so they don't wait for those.
            val today = launch {
                showingErrors {
                    val today = app.engine.today(s, includeHourly = true)
                    _state.update { it.copy(today = today) }
                    // We're in the foreground, so this read always works: push it to the widget too.
                    app.engine.refresh(today)
                }
            }
            val windows = showingErrors { app.engine.dayWindows(s) }
            launch {
                if (windows != null) showingErrors { loadNights(s, windows) }
                _state.update { it.copy(nightsLoaded = true) } // even if that failed: show what there is
            }
            if (windows != null) {
                showingErrors {
                    val history = app.engine.history(s, windows)
                    val calendar = runCatching { app.engine.calendarDays(s) }.getOrDefault(emptyList())
                    _state.update { it.copy(history = history, calendar = calendar) }
                }
            }
            today.join()
            _state.update { it.copy(loading = false) }
        }
    }

    /** Runs [block]; a failure (but not a newer reload replacing this one) shows as the error, and gives null. */
    private suspend fun <T> showingErrors(block: suspend () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(error = e.message ?: e.javaClass.simpleName) }
            null
        }

    /** The nights [windows] began with, then the sleep scores learn from them. */
    /** Every night read, left-out ones included (Settings lists them to leave out or bring back). */
    private val _allNights = MutableStateFlow<List<SleepNight>>(emptyList())
    val allNights: StateFlow<List<SleepNight>> = _allNights.asStateFlow()

    /** Nights left out of the app, by the morning they ended. */
    val removedNights: StateFlow<Set<LocalDate>> =
        app.prefs.removedNights.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Shows [nights] (all of them, as read) without the ones left out. */
    private suspend fun showNights(nights: List<SleepNight>) {
        val removed = app.prefs.removedNights.first()
        _allNights.value = nights
        _state.update { it.copy(nights = nights.filter { n -> n.wakeDate() !in removed }) }
    }

    /** Leaves out (or brings back) [night]: for one the band didn't record whole. */
    fun setNightRemoved(night: SleepNight, removed: Boolean) {
        viewModelScope.launch {
            app.prefs.setNightRemoved(night.wakeDate(), removed)
            showNights(_allNights.value.ifEmpty { _state.value.nights })
        }
    }

    private suspend fun loadNights(s: AppSettings, windows: List<DayWindow>) {
        app.prefs.seedSleepScores()
        app.prefs.seedRemovedNights()
        app.prefs.forgetEstimatesUnless(SleepScore.MODEL)
        // Google Health busy for a moment keeps the nights on screen, rather than swapping in Health
        // Connect's copy of them, which scores differently, for one reload.
        val read = app.engine.nights(s, windows, keepIfGoogleFails = _allNights.value.isNotEmpty()) ?: return
        // Sound sleep from heart rate: as kept, or read now for a night not yet settled.
        _googleHeart.value = app.engine.heartAllowed(s)
        // What counts as sound is learnt from Google's own figures, once.
        val rules = if (_googleHeart.value) app.engine.soundRules(s, read.associateBy { it.wakeDate() }) else SoundRules.DEFAULT
        val nights = app.engine.withSoundSleep(s, read, rules)
        // Shown once, with sound sleep in: a night's score is never drawn first from the stand-in
        // (deep and REM) and redrawn from heart rate a moment later, on every reload. Until then
        // the nights already on screen stay.
        showNights(nights)
        _state.update { it.copy(nightsLoaded = true) }
        // Keep each estimate beside any score entered for it.
        app.prefs.noteEstimates(nights.mapNotNull { n -> SleepScore.estimate(n)?.let { n.wakeDate() to it } }.toMap())
    }

    /**
     * For the diagnostics report: each night Google scored the current way, its score beside the
     * app's estimate and the app's own measures of the night, so where the two part can be seen
     * night by night. Nights still shown are as shown; older ones are read again (the main sleep
     * that ended that morning).
     */
    suspend fun scoreCheck(): String {
        val s = settings.value
        val entries = app.prefs.sleepScores.first().values.filter { it.date >= SleepScore.CURRENT_SINCE }.sortedBy { it.date }
        val shown = _state.value.nights.associateBy { it.wakeDate() }
        val older = entries.map { it.date }.filter { it !in shown }.toSet()
        val read = try {
            if (older.isEmpty()) emptyMap() else app.engine.nightsEndingOn(s, older)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyMap()
        }
        return buildString {
            appendLine("== Sleep scores: Google's and the app's ==")
            appendLine("night | Google | app | sleep | asleep min | restless min | interrupted min | wake-ups")
            for (e in entries) {
                val night = shown[e.date] ?: read[e.date]
                if (night == null) {
                    appendLine("${e.date} | ${e.score} | - | no sleep found")
                    continue
                }
                val measures = listOf(
                    night.asleep.toMinutes(), night.time(SleepStage.RESTLESS).toMinutes(), night.interruptions.toMinutes(),
                ).joinToString(" | ")
                val source = if (e.date in shown) "" else " (read)"
                appendLine(
                    "${e.date} | ${e.score} | ${SleepScore.estimate(night) ?: "-"} | " +
                        "${Format.time(night.start)}-${Format.time(night.end)} | $measures | ${night.fullAwakenings}$source",
                )
            }
        }
    }

    /** Starts the phone's step counter if allowed; otherwise whether to offer it. */
    private suspend fun liveStepsPrompt(): Boolean {
        val phone = app.phoneSteps
        if (phone.hasPermission()) {
            phone.start()
            return false
        }
        return phone.available && !app.prefs.liveStepsDeclined()
    }

    /** The answer to Android's "physical activity" question. */
    fun liveStepsAnswered(granted: Boolean) {
        viewModelScope.launch {
            if (granted) app.phoneSteps.start() else app.prefs.declineLiveSteps()
            _state.update { it.copy(liveStepsPrompt = false) }
        }
    }

    private suspend fun checkAccess(): Access {
        return when (health.sdkStatus()) {
            HealthConnectClient.SDK_AVAILABLE -> {
                val granted = health.grantedPermissions()
                if (!granted.containsAll(HealthSource.CORE_PERMISSIONS)) return Access.NeedsPermission
                Access.Ready(
                    backgroundSupported = runCatching { health.backgroundReadSupported() }.getOrDefault(false),
                    backgroundGranted = HealthSource.BACKGROUND_PERMISSION in granted,
                    extrasMissing = HealthSource.EXTRA_PERMISSIONS.none { it in granted },
                )
            }
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> Access.Unavailable(updateRequired = true)
            else -> Access.Unavailable(updateRequired = false)
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            app.prefs.update(transform)
            // Redraw the widget right away (new goal or style), without waiting on a data read.
            WidgetPusher.pushAll(app)
            reload()
        }
    }

    // ---------------------------------------------------------------- judgement calls

    /** Count [sleep] as main sleep (starts a new day) or as a nap. */
    fun setSleepCall(sleep: SleepSpan, main: Boolean) = adjust { app.prefs.setSleepCall(sleep, main) }

    fun clearSleepCall(sleep: SleepSpan) = adjust { app.prefs.clearSleepCall(sleep) }

    /** Keep going past an all-nighter reset instead of starting a new day there. */
    fun setResetSkipped(at: Instant, skipped: Boolean) = adjust { app.prefs.setResetSkipped(at, skipped) }

    fun setManualStart(at: Instant, present: Boolean) = adjust { app.prefs.setManualStart(at, present) }

    /** Undo every call made within [day], including on the sleep that started it. */
    fun resetDay(day: DayWindow) = adjust {
        val from = day.wokeFrom?.start ?: day.start
        app.prefs.clearOverrides(from, day.end ?: Instant.now())
    }

    private fun adjust(change: suspend () -> Unit) {
        viewModelScope.launch {
            change()
            reload()
        }
    }

    // ---------------------------------------------------------------- Google Health

    /** Why the last Google Health read failed, from the background refreshes. */
    val googleHealthError: StateFlow<String?> =
        app.prefs.googleHealthError.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _googleMessage = MutableStateFlow<String?>(null)
    /** What went wrong connecting just now, if anything. */
    val googleMessage: StateFlow<String?> = _googleMessage.asStateFlow()

    private val _googleBusy = MutableStateFlow(false)
    val googleBusy: StateFlow<Boolean> = _googleBusy.asStateFlow()

    private val _googleHeart = MutableStateFlow(false)
    /** Whether heart rate can be read, so sound sleep is measured the way Google measures it. */
    val googleHeart: StateFlow<Boolean> = _googleHeart.asStateFlow()

    /** Asks Google for heart rate; [showConsent] launches Google's consent screen when one is needed. */
    fun allowHeartRate(showConsent: (PendingIntent) -> Unit) {
        viewModelScope.launch {
            _googleBusy.value = true
            _googleMessage.value = null
            try {
                val result = app.googleHealth.authorizeHeart()
                val consent = result.pendingIntent
                if (result.hasResolution() && consent != null) showConsent(consent) else finishHeartRate(result)
            } catch (e: Exception) {
                _googleMessage.value = e.message
            } finally {
                _googleBusy.value = false
            }
        }
    }

    /** Back from Google's consent screen for heart rate. */
    fun heartConsentResult(data: Intent?) {
        viewModelScope.launch {
            val result = runCatching { app.googleHealth.resultFrom(data) }.getOrNull()
            if (result == null) _googleMessage.value = app.getString(R.string.gh_cancelled) else finishHeartRate(result)
        }
    }

    private fun finishHeartRate(result: AuthorizationResult) {
        if (result.accessToken == null || result.grantedScopes.none { it == GoogleHealth.SCOPE_HEALTH }) {
            _googleMessage.value = app.getString(R.string.gh_no_heart)
            return
        }
        app.googleHealth.keepHeartToken(result)
        _googleHeart.value = true
        _googleMessage.value = null
        reload()
    }

    /** Asks Google for access; [showConsent] launches Google's consent screen when one is needed. */
    fun connectGoogleHealth(showConsent: (PendingIntent) -> Unit) {
        viewModelScope.launch {
            _googleBusy.value = true
            _googleMessage.value = null
            try {
                val result = app.googleHealth.authorize()
                val consent = result.pendingIntent
                if (result.hasResolution() && consent != null) showConsent(consent) else finishGoogleHealth(result)
            } catch (e: Exception) {
                _googleMessage.value = e.message
            } finally {
                _googleBusy.value = false
            }
        }
    }

    /** Back from Google's consent screen. */
    fun googleConsentResult(data: Intent?) {
        viewModelScope.launch {
            val result = runCatching { app.googleHealth.resultFrom(data) }.getOrNull()
            if (result == null) _googleMessage.value = app.getString(R.string.gh_cancelled) else finishGoogleHealth(result)
        }
    }

    private suspend fun finishGoogleHealth(result: AuthorizationResult) {
        val token = result.accessToken
        if (token == null || result.grantedScopes.none { it == GoogleHealth.SCOPE_ACTIVITY }) {
            _googleMessage.value = app.getString(R.string.gh_no_access)
            return
        }
        try {
            app.googleHealth.checkLinked(token)
        } catch (e: Exception) {
            _googleMessage.value = e.message
            return
        }
        app.prefs.update { it.copy(googleHealth = true) }
        app.prefs.setGoogleHealthError(null)
        _googleMessage.value = null
        reload()
    }

    fun disconnectGoogleHealth() {
        viewModelScope.launch {
            app.prefs.update { it.copy(googleHealth = false) }
            app.prefs.setGoogleHealthError(null)
            app.googleHealth.forgetToken()
            reload()
        }
    }

    /** A day's naps with their stages, for its page. */
    suspend fun naps(window: DayWindow): List<SleepNight> = app.engine.naps(settings.value, window)

    /** A day's steps minute by minute, for zooming into. */
    suspend fun minuteSteps(window: DayWindow): List<Pair<Instant, Long>> = app.engine.minuteSteps(window, settings.value)

    /** Hour-by-hour steps for a day opened from History. */
    suspend fun hourly(window: DayWindow): List<Pair<Instant, Long>> = app.engine.hourly(window, settings.value)

    /** Days' heart rate already read, and when: earlier days kept, today's read again after a few minutes. */
    private val heartDays = mutableMapOf<LocalDate, Pair<Instant, HeartDay>>()

    /** [date]'s heart rate, midnight to midnight; null when heart rate can't be read. */
    suspend fun heartDay(date: LocalDate): HeartDay? {
        val now = Instant.now()
        heartDays[date]?.let { (at, day) ->
            if (date < LocalDate.now() || Duration.between(at, now) < Duration.ofMinutes(3)) return day
        }
        val day = app.engine.heartDay(settings.value, date) ?: return null
        heartDays[date] = now to day
        return day
    }

    /** Heart rate in windows of [window] (five seconds, or a second), for a few minutes zoomed in on. */
    suspend fun heartDetail(from: Instant, to: Instant, window: Duration): List<HeartPoint> = app.engine.heartDetail(from, to, window)

    fun permissionsToRequest(): Set<String> = HealthSource.CORE_PERMISSIONS + HealthSource.EXTRA_PERMISSIONS
    fun backgroundPermission(): Set<String> = setOf(HealthSource.BACKGROUND_PERMISSION)
}
