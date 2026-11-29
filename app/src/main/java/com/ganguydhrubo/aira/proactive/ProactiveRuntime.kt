package com.ganguydhrubo.aira.proactive

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.text.format.DateUtils
import android.util.Log
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.proactive.CatchUp
import com.ganguydhrubo.aira.core.proactive.GrantResult
import com.ganguydhrubo.aira.core.proactive.ListenerGrant
import com.ganguydhrubo.aira.core.proactive.LiveUpdates
import com.ganguydhrubo.aira.core.proactive.NoticeDedup
import com.ganguydhrubo.aira.core.proactive.NoticeFilter
import com.ganguydhrubo.aira.core.proactive.NoticeHints
import com.ganguydhrubo.aira.core.proactive.NoticeInbox
import com.ganguydhrubo.aira.core.proactive.LearnLevel
import com.ganguydhrubo.aira.core.proactive.SourceTier
import com.ganguydhrubo.aira.core.proactive.NoticeRecord
import com.ganguydhrubo.aira.core.proactive.NoticeShapes
import com.ganguydhrubo.aira.core.proactive.NoticeView
import com.ganguydhrubo.aira.core.proactive.NoticeSource
import com.ganguydhrubo.aira.core.proactive.NoticeTalk
import com.ganguydhrubo.aira.core.proactive.TriageConsent
import com.ganguydhrubo.aira.core.proactive.TriageTarget
import com.ganguydhrubo.aira.core.device.shell.ShellCommandRunner
import com.ganguydhrubo.aira.i18n.AppLanguage
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.settings.KeystoreKeyCipher
import com.ganguydhrubo.aira.settings.ui.classifierLanguage
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The proactive feature (entry on the settings home page, off by default): reads notifications of the apps the user selected, filters and deduplicates them, and puts them in an in-memory inbox.
 * After the user confirms which provider and model may receive notification text (lightweight, not the main model): [TriageRunner] judges each app's batches as ignore, note or
 * worth a reminder, with results only in memory; [LearnRunner] digests topics, contacts and message digests of every level from them, stored encrypted on this device. If not confirmed, or if the provider and model actually to be used
 * differ from the confirmed ones, nothing is sent.
 *
 * Not read when the screen is off or locked: on seeing locked it records the time and asks the system to unbind the listener; after unlock it asks the system to rebind, and once connected catches up what was posted after the lock and is still in the shade.
 * If rebind was requested but it did not connect (the system itself did not bind the listener, and that request has no effect on it), the system is made to register it again, see [ListenerReconnect].
 * Lock state is watched by [ProactiveLockWatch]: broadcasts are only "look again" hints, and the state is read from the system each time; when the screen is off nothing is done on a timer, so the phone is not woken for this feature.
 * All processing is on one serial coroutine, and system callbacks only throw work over to it.
 */
class ProactiveRuntime(
    context: Context,
    private val flags: FeatureFlags,
    val allowed: NoticeAllowStore,
    /** The state of "App access" right now; when unreadable the proactive feature is wholly paused (see [AppGate]). */
    private val access: () -> AppGate,
    /** Emits once whenever "App access" changes (the current one first when collection starts): once disabled, what was already received is removed too; when it goes from unreadable to readable, look again. */
    private val accessChanges: Flow<AppGate>,
    /** The shell command channel used by "Authorize via Aira assistant"; fetched only when the user taps the button, and phone abilities are not touched while the feature is off. */
    private val shellRunner: () -> ShellCommandRunner,
    /** The model, usage and "a task is running" that triage needs; not touched while triage is off. */
    private val triageHooks: TriageHooks,
) {
    private val app = context.applicationContext
    private val prefs = ProactivePrefs(app.getSharedPreferences(ProactivePrefs.FILE, Context.MODE_PRIVATE))
    // Apps the user last chose "do not read" whose list file was not written: do that first, then the rest (no step below reads the list before this)
    init { AllowEdits.replay(allowed, prefs) }
    private val power = app.getSystemService(PowerManager::class.java)
    private val keyguard = app.getSystemService(KeyguardManager::class.java)
    private val component = ComponentName(app, NoticeListenerService::class.java)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val lock = ProactiveLockWatch({ ProactiveLockWatch.Reading(power.isInteractive, keyguard.isKeyguardLocked) }, scope)

    val inbox = NoticeInbox()
    private val dedup: NoticeDedup = NoticeDedup.decode(prefs.dedup)
    /** Status displays resent repeatedly by an app (navigation announcements and the like) are recognised and not accepted; in memory only. */
    private val live = LiveUpdates()
    private val policy = ProactiveLockPolicy(prefs.lastLockedAtMs)

    private val _enabled = MutableStateFlow(false)
    /** Master switch (usable on this build and turned on). Triage and digest look only at it and [consent]. */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    private val _consent = MutableStateFlow(prefs.consent)
    /** The provider and model the user consented to send notification text to (shared by triage and digest); without it nothing is sent. */
    val consent: StateFlow<TriageConsent?> = _consent.asStateFlow()
    private val _triageLimit = MutableStateFlow(flags.proactiveDailyTokenBudget())
    /** Daily token limit of the proactive feature. */
    val triageLimit: StateFlow<Long> = _triageLimit.asStateFlow()
    /** Shared by triage and digest: the proactive feature's background requests go one at a time. */
    private val requests = RequestSlot()
    private val triage = TriageRunner(
        inbox, triageHooks,
        on = { _enabled.value },
        consent = { _consent.value },
        budgetLimit = flags::proactiveDailyTokenBudget,
        language = ::triageLanguage,
        log = { Log.i(TAG, it) },
        surfaceCap = { _learnLevel.value.surfaceCap },
        suspended = { !access().known },
        slot = requests,
    )
    val triageState = triage.state

    private val _learnOptOut = MutableStateFlow(prefs.learnOptOut)
    /** Apps whose source tier is "Low": their notifications are read, but not learned from. */
    val learnOptOut: StateFlow<Set<String>> = _learnOptOut.asStateFlow()
    private val _learnSensitive = MutableStateFlow(prefs.learnSensitive)
    /** "Sensitive inference" switch; default off. */
    val learnSensitive: StateFlow<Boolean> = _learnSensitive.asStateFlow()
    private val _learnLevel = MutableStateFlow(LearnLevel.ofWire(prefs.learnLevel))
    /** Aggressiveness (default the most conservative tier). */
    val learnLevel: StateFlow<LearnLevel> = _learnLevel.asStateFlow()
    private val _learnHigh = MutableStateFlow(prefs.learnHigh)
    /** Apps whose source tier is set to "High". */
    val learnHigh: StateFlow<Set<String>> = _learnHigh.asStateFlow()
    private val _learnDigest = MutableStateFlow(prefs.learnDigest)
    /** "Daily message digest" switch (default off): when on, raw notification text is stored encrypted on this device, at most two days. */
    val learnDigest: StateFlow<Boolean> = _learnDigest.asStateFlow()
    private val learn = LearnRunner(
        triageHooks,
        on = { _enabled.value },
        consent = { _consent.value },
        budgetLimit = flags::proactiveDailyTokenBudget,
        language = ::triageLanguage,
        eligible = { pkg -> BlockedApps.learnEligible(pkg, allowed.current(), _learnOptOut.value, access().blocked) },
        suspended = { !access().known },
        slot = requests,
        sensitive = { _learnSensitive.value },
        store = TopicPoolFile(app.filesDir, KeystoreKeyCipher(TopicPoolFile.KEY_ALIAS)),
        digest = { _learnDigest.value },
        journalStore = NoticeJournalFile(app.filesDir, KeystoreKeyCipher(NoticeJournalFile.KEY_ALIAS)),
        digestStore = DigestFile(app.filesDir, KeystoreKeyCipher(DigestFile.KEY_ALIAS)),
        appLabel = { com.ganguydhrubo.aira.task.ConfirmationNotifier.appLabel(app, it) },
        contactStore = ContactPoolFile(app.filesDir, KeystoreKeyCipher(ContactPoolFile.KEY_ALIAS)),
        purges = prefs,
        log = { Log.i(TAG, it) },
    )
    val learnState = learn.state
    val learnTopics = learn.topics
    val learnTopicsBlocked = learn.topicsBlocked
    val learnDigestRemoved = learn.digestRemoved
    val learnDigestRemovedDays = learn.digestRemovedDays
    val learnContactsView = learn.contactsView
    /** Sentences collected by the daily message digest (segment digests). */
    val learnDigestNotes = learn.digestNotes
    /** Daily digests of each day, newest first. */
    val learnDigestDays = learn.digestDays
    val learnDigestWeeks = learn.digestWeeks
    val learnDigestMonths = learn.digestMonths

    @Volatile private var service: NoticeListenerService? = null
    private val connected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = connected.asStateFlow()

    /** Whether the "App access" setting can be read (for the status card on the settings page; accurate even when not watching). When unreadable the proactive feature is wholly paused. */
    val accessKnown: Flow<Boolean> = accessChanges.map { it.known }.distinctUntilChanged()
    fun accessKnownNow(): Boolean = access().known
    /** The watch that exists only while running (feature on, and not during "full exit"): lock broadcasts and state collection. */
    private var watching: Job? = null
    private var receiver: BroadcastReceiver? = null
    /** The moment of waiting to see whether it connected after a rebind request (see [reconnectLater]). */
    private var reconnecting: Job? = null

    /** Master switch: the entry is on the settings home page, visible and switchable off in every build. */
    private fun wanted(): Boolean = flags.proactive()

    /**
     * Called once when the feature is on and the process starts, or the user comes back from "full exit" (AiraApp calls it only when the switch is on).
     * When [paused] is true (during full exit) it only aligns the component state with the switch and does not start watching.
     */
    fun start(paused: Boolean) {
        val on = wanted()
        _enabled.value = on
        if (on) enableComponent()
        if (on && !paused) scope.launch { begin() }
    }

    /**
     * Called on "full exit": stop watching and ask the system to unbind; the switch and the allow list are untouched. If the system later starts the process for another service
     * and binds the listener again, [onConnected] sees it is not watching and unbinds again; when the user reopens Aira, [start] restores it.
     */
    fun pause() {
        scope.launch {
            end()
            unbind()
        }
    }

    /**
     * The master switch on the settings page: the only entry that changes the switch. When turning on, [target] is the provider and model shown to the user in the confirmation dialog, and consent is recorded against it
     * (null when no model is configured: it collects without sending anything, and the user confirms on the page after a model is set up). When turning off, consent is cleared too: turning on again needs reconfirmation.
     * Turning off does not delete what was already digested (topics, contacts, digests of every level): the user clears those; raw notification text and unprocessed in-memory items are cleared.
     */
    fun setEnabled(on: Boolean, target: TriageTarget? = null) {
        flags.setProactive(on)
        setConsent(TriageConsent.afterSwitch(on, target, _consent.value))
        _enabled.value = on
        scope.launch {
            if (on) {
                // The backlog already in the shade before turning on is not accepted at all
                prefs.enabledAtMs = System.currentTimeMillis()
                enableComponent()
                begin()
            } else {
                // Turning off only asks the system to unbind and does not disable the component: on a real device (Android 16), once the component is disabled the system takes back notification access,
                // and turning on again would need the user to grant it again. After unbinding the system no longer delivers notifications; when the process restarts and the system binds again, [onConnected] unbinds once more.
                end()
                unbind()
                inbox.clear()
                triage.clear()
                learn.clear()
                dedup.clear()
                live.clear()
                prefs.clearDedup()
            }
        }
    }

    /**
     * Whether the system settings have given Aira notification access. Ask the notification service itself, do not read the `enabled_notification_listeners` setting:
     * on a real device that setting keeps the old value after access is taken back.
     */
    fun authorized(): Boolean = runCatching {
        app.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component)
    }.getOrDefault(false)

    private val granting = Mutex()

    /**
     * Called after the user taps "Authorize via Aira assistant" on the proactive page and confirms: through the built-in assistant (or a paired connection) grant the listener notification access as the shell identity.
     * Triggered only by the user, never automatically in the background; it runs to completion even if the user leaves the page (a granted access needs a rebind). Only one at a time (later ones queue, and when their turn comes, if already granted they count as success).
     * After it takes effect, ask the system to rebind the same way as for unlock, without leaving the page. The log records only the result category and truncated command output, never notification content.
     */
    suspend fun grantViaHelper(): GrantResult = execScope.async { granting.withLock { grantLocked() } }.await()

    private suspend fun grantLocked(): GrantResult {
        val command = ListenerGrant.command(component.packageName, component.className)
        val r = ListenerGrant.run(
            command,
            // Calls through the command channel block and do not respond to cancellation: run in a separate coroutine, and on timeout only give up waiting, without waiting for it to return
            exec = { cmd -> execScope.async { shellRunner().exec(cmd) }.await() },
            authorized = ::authorized,
            ensureEnabled = ::enableComponent,
            onGranted = { scope.launch { if (watching != null && !connected.value) run(listOf(ProactiveLockPolicy.Action.Rebind)) } },
        )
        when (r) {
            is GrantResult.Refused -> Log.i(TAG, "helper grant refused: ${r.output}")
            else -> Log.i(TAG, "helper grant: ${r.javaClass.simpleName}")
        }
        return r
    }

    private val execScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // ---- Triage ----

    /** The provider and model triage will actually use; null when no model is configured. Fetched by this page only while the proactive feature is on. */
    fun triageTarget(): TriageTarget? = triageHooks.target()

    /**
     * The user agreed in the confirmation dialog to send notifications to [target] (master switch on but never consented, or after the provider or model changed): record consent against it,
     * and triage and digest carry on.
     */
    fun confirmModel(target: TriageTarget) {
        setConsent(TriageConsent.of(target))
        scope.launch { triage.poke(); learn.poke() }
    }

    private fun setConsent(consent: TriageConsent?) {
        prefs.consent = consent
        _consent.value = consent
    }

    /**
     * Whether to read this app's notifications and at which tier: [tier] null means do not read (removed from the list, and the tier reset); otherwise add it to the list and set this tier.
     * When not reading, or set to "Low", its already accepted events, stored raw text and the sentences in digests of every level that relied on it are removed together -- also done while the master switch is off.
     *
     * Returns whether the list was saved. When not saved (storage full and the like): an app to be added is not added, and tiers and stored data are untouched;
     * "do not read" still takes effect and what should be deleted is deleted (this is what the user wants, regardless of whether the file was written), and it is remembered and redone after restart. The page uses this to prompt trying again.
     */
    fun setAppReading(packageName: String, tier: SourceTier?): Boolean {
        val saved = AllowEdits.set(allowed, prefs, packageName, tier != null)
        if (!saved && tier != null) return false
        storeTier(packageName, tier ?: SourceTier.Mid)
        scope.launch { if (tier == null || tier == SourceTier.Low) learn.forgetApps(setOf(packageName)) else learn.poke() }
        return saved
    }

    /** "Sensitive inference" switch; when turned off and [deleteExisting] is true, delete the stored sensitive topics (otherwise keep them, but add no more). */
    fun setLearnSensitive(on: Boolean, deleteExisting: Boolean = false) {
        prefs.learnSensitive = on
        _learnSensitive.value = on
        scope.launch { if (!on && deleteExisting) learn.deleteSensitive() }
    }

    /**
     * The "from notifications" section to bring into this task (what qualifies among daily digests and knowledge about the user); null when the proactive feature or digest is off, at the most conservative tier,
     * or nothing qualifies. It reads what was collected and does not call the model; read on the serial coroutine.
     */
    suspend fun observedForTasks(): String? {
        if (!FeatureFlags.get(app).proactive()) return null
        // Starting a task must not be held up by the proactive serial coroutine: if it is busy (reading or writing files) wait a short while, and if it does not come in time do not bring it this time
        return kotlinx.coroutines.withTimeoutOrNull(OBSERVED_WAIT_MS) { scope.async { learn.observed(_learnLevel.value, ::learnTier) }.await() }
    }

    /**
     * The source used by the task to read the last two days of notifications (notices_read tool). If the proactive feature, digest or "Daily message digest" is not all on, or the aggressiveness is the most conservative tier: null,
     * and the tool does not appear. At read time it filters again by the switches and tiers at that moment (the user may change settings while a task runs).
     */
    fun noticeSource(): NoticeSource? {
        if (!tasksMayReadNotices(_enabled.value && FeatureFlags.get(app).proactive(), _learnDigest.value, _learnLevel.value)) return null
        return object : NoticeSource {
            override val zone: java.time.ZoneId get() = java.time.ZoneId.systemDefault()
            override fun appLabel(packageName: String) = com.ganguydhrubo.aira.task.ConfirmationNotifier.appLabel(app, packageName)
            // Waited too long, the stored data cannot be read, or switched off while the task runs: null, and the tool reports it cannot be read (not "nothing was received")
            override suspend fun read(fromMs: Long, toMs: Long): NoticeView? =
                kotlinx.coroutines.withTimeoutOrNull(NOTICES_WAIT_MS) {
                    scope.async { learn.notices(fromMs, toMs, _learnLevel.value, ::learnTier) }.await()
                }
            override suspend fun digests(level: com.ganguydhrubo.aira.core.proactive.DigestLevel): com.ganguydhrubo.aira.core.proactive.DigestsView? =
                kotlinx.coroutines.withTimeoutOrNull(NOTICES_WAIT_MS) {
                    scope.async { learn.digests(level, _learnLevel.value, ::learnTier) }.await()
                }
        }
    }

    /** Aggressiveness: only swaps in a different set of thresholds; what was already collected is untouched. */
    fun setLearnLevel(level: LearnLevel) {
        prefs.learnLevel = level.wire
        _learnLevel.value = level
    }

    /** This app's source tier: one in "do not learn from it" is Low, one raised is High, the rest are Medium. */
    fun learnTier(packageName: String): SourceTier = when (packageName) {
        in _learnOptOut.value -> SourceTier.Low
        in _learnHigh.value -> SourceTier.High
        else -> SourceTier.Mid
    }

    /** Change an app's source tier. Setting it to Low means "do not learn from it": its already accepted events, raw text and sentences are removed together (done on the serial coroutine). */
    fun setLearnTier(packageName: String, tier: SourceTier) {
        storeTier(packageName, tier)
        scope.launch { if (tier == SourceTier.Low) learn.forgetApps(setOf(packageName)) else learn.poke() }
    }

    /** Record the tier (the state flow changes first, and what runs on the serial coroutine runs afterwards: they read the changed value). */
    private fun storeTier(packageName: String, tier: SourceTier) {
        val high = if (tier == SourceTier.High) _learnHigh.value + packageName else _learnHigh.value - packageName
        prefs.learnHigh = high
        _learnHigh.value = high
        val low = if (tier == SourceTier.Low) _learnOptOut.value + packageName else _learnOptOut.value - packageName
        prefs.learnOptOut = low
        _learnOptOut.value = low
    }

    /** "Daily message digest" switch; when turned off the stored raw notification text is deleted too (sentences already digested and digests of every level stay); done on the serial coroutine. */
    fun setLearnDigest(on: Boolean) {
        prefs.learnDigest = on
        _learnDigest.value = on
        scope.launch { learn.poke() }
    }

    /** Actions on the digest page (reading the topic pool, deleting a topic and the like) are thrown over to the serial coroutine. */
    internal fun onLearn(block: LearnRunner.() -> Unit) {
        scope.launch { learn.block() }
    }

    /** For the page: which notifications a segment-digest sentence was written from. Waiting too long (the serial coroutine is busy reading or writing files) counts as unreadable. */
    internal suspend fun learnRaw(note: com.ganguydhrubo.aira.core.proactive.DigestNote): RawNotices =
        kotlinx.coroutines.withTimeoutOrNull(NOTICES_WAIT_MS) { scope.async { learn.rawFor(note) }.await() } ?: RawNotices.Unavailable

    fun retryTriage() {
        scope.launch { triage.retryFailed() }
    }

    fun setTriageBudget(limit: Long) {
        flags.setProactiveDailyTokenBudget(limit)
        _triageLimit.value = flags.proactiveDailyTokenBudget()
        scope.launch { triage.budgetChanged(); learn.budgetChanged() }
    }

    /** Tokens and number of requests the proactive feature has used today. */
    fun triageUsage(): Pair<Long, Long> = triageHooks.tokensToday() to triageHooks.callsToday()

    fun usageVersion(): StateFlow<Long> = triageHooks.usageVersion()

    /** The reason is written in the interface language (the same wording as the app categories). */
    private fun triageLanguage(): String {
        val tag = runCatching { AppLanguage.current(app).tag }.getOrNull()
        val locale = tag?.let(java.util.Locale::forLanguageTag) ?: app.resources.configuration.locales[0]
        return classifierLanguage(locale)
    }

    // ---- Callbacks forwarded from the service ----

    internal fun onConnected(s: NoticeListenerService) = scope.launch {
        service = s
        connected.value = true
        if (watching == null) {
            // Feature off, or started by the system during full exit: do not read, ask the system to unbind
            unbind()
            return@launch
        }
        run(policy.connected(readLocked(), System.currentTimeMillis()))
    }

    internal fun onDisconnected(s: NoticeListenerService) = scope.launch {
        if (service === s) {
            service = null
            connected.value = false
        }
    }

    internal fun onPosted(sbn: StatusBarNotification) = scope.launch {
        if (watching == null) return@launch
        if (readLocked()) {
            run(policy.ignoredWhileLocked(sbn.postTime, connected.value))
            return@launch
        }
        ingest(sbn)
    }

    internal fun onSeen(key: String, reason: Int) = scope.launch {
        hintBoard.dismissed(key)
        inbox.remove(key)
        learn.removed(key, reason)
        // The user dealt with this one: the next one on the same key counts from the start, and is not counted as "the same one being resent" (see [LiveUpdates.ended])
        live.ended(key)
    }

    // ---- Internal ----

    private fun begin() {
        if (watching != null) return
        val r = object : BroadcastReceiver() {
            // Broadcasts arrive on the main thread: throw them over to the serial coroutine to read, so they do not run concurrently with polling and [readLocked]
            override fun onReceive(context: Context, intent: Intent) {
                scope.launch { lock.refresh() }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            app.registerReceiver(r, filter)
        }
        receiver = r
        lock.start()
        var handled = lock.locked.value
        run(policy.start(handled, connected.value))
        watching = scope.launch {
            // Handle only values different from last time: changes between starting to watch and starting to collect are not missed either
            launch { lock.locked.collect { locked ->
                if (locked == handled) return@collect
                handled = locked
                run(if (locked) policy.locked(System.currentTimeMillis(), connected.value) else policy.unlocked(connected.value))
            } }
            // For an app that was unticked, its already accepted records are removed too
            launch {
                allowed.state.collect { set ->
                    inbox.removePackages { it in set }
                    // The triage batch in flight for an unticked app is also cancelled (same as being disabled in "App access")
                    triage.dropApps { it in set }
                    learn.poke()
                }
            }
            // For an app disabled in "App access", its already accepted records, pending triage and pending digest are removed, and in-flight requests cancelled.
            // When that setting cannot be read nothing is deleted (we do not know which are disabled); only triage and digest look again: they stop in-flight requests and wait
            launch { accessChanges.collect { gate -> BlockedApps.accessChanged(gate, inbox, triage, learn) } }
            // Triage runs only while watching; the lock state is the same one the watch uses
            launch { triage.watch(lock.locked) { readLocked() } }
            launch { learn.watch(lock.locked) { readLocked() } }
        }
    }

    private fun end() {
        reconnecting?.cancel()
        reconnecting = null
        watching?.cancel()
        watching = null
        lock.stop()
        receiver?.let { runCatching { app.unregisterReceiver(it) } }
        receiver = null
    }

    private fun readLocked(): Boolean {
        lock.refresh()
        return lock.locked.value
    }

    private fun run(actions: List<ProactiveLockPolicy.Action>) {
        for (a in actions) when (a) {
            is ProactiveLockPolicy.Action.PersistLockedAt -> prefs.lastLockedAtMs = a.atMs
            ProactiveLockPolicy.Action.Unbind -> unbind()
            ProactiveLockPolicy.Action.Rebind -> {
                runCatching { NotificationListenerService.requestRebind(component) }
                    .onFailure { Log.i(TAG, "rebind refused: ${it.javaClass.simpleName}") }
                reconnectLater()
            }
            ProactiveLockPolicy.Action.CatchUp -> catchUp()
        }
    }

    /**
     * Look again a while after asking for a rebind: if still not connected, most likely the system itself did not bind (see [ListenerReconnect]) and that request has no effect on it,
     * so switch to unbinding by component name first and then rebinding. Each rebind request gets only this one extra; if that does not work, wait for the next unlock or for Aira to be opened.
     */
    private fun reconnectLater() {
        reconnecting?.cancel()
        reconnecting = scope.launch {
            delay(ListenerReconnect.WAIT_MS)
            val step = ListenerReconnect.next(watching != null, readLocked(), connected.value, authorized(), Build.VERSION.SDK_INT)
            // The second condition is the same as the one in [ListenerReconnect.next]; it is written again here only so the compile-time version check can see it
            if (step != ListenerReconnect.Step.Reregister || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return@launch
            runCatching {
                NotificationListenerService.requestUnbind(component)
                NotificationListenerService.requestRebind(component)
            }.onSuccess { Log.i(TAG, "listener not bound after rebind, asked the system to register it again") }
                .onFailure { Log.i(TAG, "re-register refused: ${it.javaClass.simpleName}") }
        }
    }

    /**
     * After the unbind request is sent the system no longer delivers callbacks, and the disconnect callback may come late: treat it as disconnected once the request is sent,
     * so that during this time an unlock is not taken as "still connected" and the rebind skipped.
     */
    private fun unbind() {
        val s = service ?: return
        if (s.unbindQuietly()) {
            service = null
            connected.value = false
        }
    }

    private fun catchUp() {
        // The listener is not connected and the shade cannot be read: this catch-up did not complete and is still owed (try again at the next unlock, connect or new notification)
        val s = service ?: return
        val active = s.activeOrNull() ?: return Unit.also { Log.i(TAG, "catch-up read failed, still owed") }
        // The shade was read: first reconcile with the inbox -- the listener was unbound during the lock, so notifications that were handled, withdrawn or timed out have no callback,
        // and if not reconciled they stay in the inbox and in the reminder count, and tapping would write a reminder for one long gone.
        // Reconcile using all the keys in the shade (not only those of the apps we read); what is removed this way does not count as the user "opening" or "swiping away", and is not recorded for digesting
        try {
            val dropped = inbox.retainKeys(active.mapNotNullTo(HashSet()) { it.key })
            if (dropped > 0) Log.i(TAG, "catch-up dropped $dropped records no longer in the shade")
            val records = active.mapNotNull { sbn -> gatedRecord(sbn) }
            // Keep the lock time a few seconds earlier: callbacks queued before unbinding and dropped by the system are also caught up, and duplicates are blocked by deduplication
            CatchUp.select(records, prefs.enabledAtMs, policy.lockedAtMs - CATCH_UP_SLACK_MS).forEach(::admit)
        } finally {
            // What is owed is "read the shade once": once read it counts as paid. An error while accepting one item must not keep it owed (every new notification would retry and get stuck on the same one)
            policy.caughtUp()
        }
    }

    /** [sbn] arrived while not locked (the caller already checked the lock state). */
    private fun ingest(sbn: StatusBarNotification) {
        try {
            val r = gatedRecord(sbn) ?: return
            // Live notifications also keep to "nothing from before turning on is accepted" (the system occasionally resends old notifications)
            if (r.postedAtMs > prefs.enabledAtMs) admit(r)
        } finally {
            // The last catch-up was not read successfully and is still owed: now that a notification arrived and the listener is connected, try once more (accept the one just arrived first; duplicates are blocked by deduplication)
            if (policy.catchUpOwed) run(policy.retry(locked = false, connected = connected.value))
        }
    }

    /** The package-name gate, before reading notification content: apps not on the allow list (or Aira itself, or disabled in App access) are not even read for content. */
    private fun gatedRecord(sbn: StatusBarNotification): NoticeRecord? {
        val pkg = sbn.packageName ?: return null
        if (!BlockedApps.readable(pkg, allowed.current(), access())) return null
        return NoticeMapper.read(sbn)?.copy(importance = service?.importanceOf(sbn.key))?.toRecord()
    }

    private fun admit(raw: NoticeRecord) {
        inbox.noteReceived()
        // After cleaning, split the conversation, the speaker and the message according to the app's format (see [NoticeShapes]), and use the split result from here on
        val r = NoticeShapes.apply(NoticeFilter.sanitize(raw))
        if (!BlockedApps.admits(r, allowed.current(), access())) return
        // Status displays resent over and over by an app (navigation announcements and the like) are not accepted; when one is first recognised, the items accepted just before it are also removed (see [LiveUpdates])
        when (live.observe(r)) {
            LiveUpdates.Verdict.Normal -> {}
            LiveUpdates.Verdict.Live -> return
            LiveUpdates.Verdict.BecameLive -> {
                // Record only which app and whether it made a sound, not the content
                Log.i(TAG, "status display, not taken: ${r.packageName} silent=${r.silent}")
                hintBoard.withdraw(r.key)
                inbox.remove(r.key)
                learn.dropLive(r.key, r.packageName, r.postedAtMs - LiveUpdates.WINDOW_MS)
                return
            }
        }
        val admitted = dedup.admit(r) ?: return
        prefs.dedup = dedup.encode()
        inbox.add(r)
        // Digest takes the messages seen only this time (conversation-style notifications), not just the notification body
        learn.capture(r, admitted.newMessages)
    }

    /**
     * In the manifest the listener component is disabled by default (for someone who never used this feature, Aira is not in the system's "Notification access" list); enabled the first time the feature is turned on,
     * and not disabled again after that (disabling makes the system take back access, see [setEnabled]).
     */
    private fun enableComponent() {
        val pm = app.packageManager
        runCatching {
            if (pm.getComponentEnabledSetting(component) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            }
        }.onFailure { Log.w(TAG, "cannot enable the notification listener", it) }
    }

    // ---- Worth a reminder (see [NoticeHints]): in memory only, the capsule gives only the count; only on tapping is it written as one message from Aira in a conversation (see [NoticeTalks]) ----

    private val hintBoard = NoticeHints()
    /** The few judged worth a reminder that are still in the inbox, and the count not yet seen. */
    val hints: StateFlow<NoticeHints.State> = hintBoard.state

    private val talks = NoticeTalks(com.ganguydhrubo.aira.chat.ConversationStore.shared(app), prefs)

    /**
     * The user opened the reminder (the number on the floating window, or that row on the proactive page): write the not-yet-seen items as one message from Aira, put it in today's reminder conversation,
     * set it as the current conversation, and mark these as seen (see [NoticeTalks.open]). Returns that conversation's id; null if there is nothing to open or the write failed. No model call.
     */
    suspend fun openHintTalk(): String? {
        val now = System.currentTimeMillis()
        return try {
            talks.open(hintBoard, now) { fresh ->
                NoticeTalk.compose(fresh.map { talkItem(it, now) }, talkCopy())?.let {
                    NoticeTalks.Draft(
                        it.text, tr(R.string.notice_talk_title, DateUtils.formatDateTime(app, now, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR)),
                        shown = it.shown,
                    )
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not open the notice talk: ${e.javaClass.simpleName}")
            null
        }
    }

    /** App names are read from the system by package name (not the text in the notification); a time from today is written as hours and minutes only. */
    private fun talkItem(h: com.ganguydhrubo.aira.core.proactive.NoticeHint, now: Long) = NoticeTalk.Item(
        app = com.ganguydhrubo.aira.task.ConfirmationNotifier.appLabel(app, h.packageName),
        time = DateUtils.formatSameDayTime(h.postedAtMs, now, java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).toString(),
        title = h.title, text = h.text, reason = h.reason,
    )

    private fun talkCopy() = NoticeTalk.Copy(
        intro = { tr(R.string.notice_talk_intro, it) },
        reason = { tr(R.string.notice_hint_reason, it) },
        more = { tr(R.string.notice_talk_more, it) },
        outro = tr(R.string.notice_talk_outro),
    )

    init {
        // Reconcile only when the inbox, triage results or master switch change; not timed
        scope.launch {
            combine(inbox.state, triage.state, _enabled) { box, t, on -> Triple(box.records, t.marks, on) }
                .collect { (records, marks, on) -> hintBoard.sync(records, marks, on) }
        }
    }

    companion object {
        /** How long a task waits at start for the "from notifications" section at most. */
        private const val OBSERVED_WAIT_MS = 2_000L
        /** How long a task waits at most when reading notifications (file reads and decryption are on the proactive coroutine). */
        private const val NOTICES_WAIT_MS = 5_000L

        /** Whether a task can have the notification-reading tool: the proactive feature and "Daily message digest" are both on, and the aggressiveness is not the most conservative tier. */
        internal fun tasksMayReadNotices(proactive: Boolean, digest: Boolean, level: LearnLevel): Boolean =
            proactive && digest && level.intoTasks.isNotEmpty()
        private const val TAG = "AiraProactive"
        private const val CATCH_UP_SLACK_MS = 5_000L

        fun create(
            context: Context, access: () -> AppGate, accessChanges: Flow<AppGate>, triage: TriageHooks,
            shellRunner: () -> ShellCommandRunner,
        ) = ProactiveRuntime(
            context, FeatureFlags.get(context),
            NoticeAllowStore(File(context.applicationContext.filesDir, "proactive-allow.json")), access, accessChanges, shellRunner, triage,
        )
    }
}
