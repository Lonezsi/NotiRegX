package com.notiregx.app

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.util.LruCache
import com.notiregx.app.data.Storage
import com.notiregx.app.model.Delivery
import com.notiregx.app.model.InteractionLog
import com.notiregx.app.model.PeopleBook
import com.notiregx.app.model.Rule
import com.notiregx.app.model.SenderStats
import com.notiregx.app.model.Notification
import com.notiregx.app.model.RuleManager
import com.notiregx.app.model.VibrationLog
import com.notiregx.app.service.Alerter
import com.notiregx.app.service.BundleNotifier
import com.notiregx.app.service.DigestReceiver
import com.notiregx.app.service.RecapReceiver
import com.notiregx.app.model.Recap
import com.notiregx.app.model.Alias
import com.notiregx.app.model.Friendship
import com.notiregx.app.model.Reminders
import com.notiregx.app.service.NotificationReader
import com.notiregx.app.service.SystemVibrationReader
import com.notiregx.app.service.Watchdog
import com.notiregx.app.model.WatchdogPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class NotiRegXApp : Application() {
    lateinit var settings: Settings
        private set
    lateinit var ruleManager: RuleManager
        private set
    lateinit var reader: NotificationReader
        private set
    lateinit var vibrationLog: VibrationLog
        private set
    lateinit var systemVibrations: SystemVibrationReader
        private set
    lateinit var alerter: Alerter
        private set
    lateinit var interactions: InteractionLog
        private set
    lateinit var senderStats: SenderStats
        private set
    lateinit var people: PeopleBook
        private set
    lateinit var watchdog: Watchdog
        private set
    lateinit var updater: com.notiregx.app.service.Updater
        private set

    /** Whether Android currently has the notification listener connected, i.e. filtering works. */
    val listenerConnected = MutableStateFlow(false)
    private lateinit var storage: Storage
    private lateinit var bundleNotifier: BundleNotifier

    /**
     * Click actions of captured notifications, by notification id. PendingIntents can't be
     * written to disk, so these only live as long as the process.
     */
    val contentIntents = LruCache<Long, PendingIntent>(500)

    /** Whether a companion device is linked, which is what allows silencing other apps' channels. */
    val companionLinked = MutableStateFlow(false)

    /** Result of the last channel-silencing attempt, published by the listener service. */
    val muteStatus = MutableStateFlow(MuteStatus())

    /** Apps whose notification vibration is turned off, published by the listener service. */
    val vibrationMuted = MutableStateFlow<Set<String>>(emptySet())

    /** Mute (true) / unmute (false) requests for an app's notification vibration, served by the listener. */
    val vibrationMuteRequests = MutableSharedFlow<Pair<String, Boolean>>(extraBufferCapacity = 8)

    /** Errors from the last vibration mute request, for the UI to show. */
    val vibrationMuteError = MutableStateFlow<String?>(null)

    /** The last raw system vibration dump, for sending along when parsing goes wrong. */
    @Volatile
    var lastVibrationDump: String? = null
        private set

    private val scope = MainScope()

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        storage = Storage(filesDir)
        val peopleLog = storage.loadPeopleLog()
        ruleManager = RuleManager(storage.loadRules(), storage.loadRecent(), idFloor = peopleLog.maxOfOrNull { it.notification.id } ?: 0L)
        vibrationLog = VibrationLog(storage.loadVibrations())
        interactions = InteractionLog(storage.loadInteractions())
        senderStats = SenderStats(storage.loadSenders())
        people = PeopleBook(storage.loadPeople(), peopleLog)
        // Once: undo edit and unsend marks that versions before 1.2.0 got wrong.
        val once = getSharedPreferences("migrations", MODE_PRIVATE)
        if (!once.getBoolean("tidy_marks_1", false)) {
            if (people.tidyMarks() > 0) storage.savePeopleLog(people.log.value)
            once.edit().putBoolean("tidy_marks_1", true).apply()
        }
        if (senderStats.senders.value.isEmpty()) {
            senderStats.backfill(ruleManager.recent.value.map { it.notification } + ruleManager.rules.value.flatMap { it.history })
        }
        reader = NotificationReader(this)
        systemVibrations = SystemVibrationReader(this, reader)
        bundleNotifier = BundleNotifier(this)
        alerter = Alerter(this)
        companionLinked.value = settings.isCompanionLinked()
        watchdog = Watchdog(this)
        watchdog.schedule()
        updater = com.notiregx.app.service.Updater(this, autoUpdate = { settings.autoUpdate.value })
        scheduleRecap()

        scope.launch { ruleManager.rules.drop(1).collect { storage.saveRules(it) } }
        scope.launch { ruleManager.recent.drop(1).debounce(SAVE_DELAY_MS).collect { storage.saveRecent(it) } }
        scope.launch { vibrationLog.events.drop(1).debounce(SAVE_DELAY_MS).collect { storage.saveVibrations(it) } }
        scope.launch { interactions.events.drop(1).debounce(SAVE_DELAY_MS).collect { storage.saveInteractions(it) } }
        scope.launch { senderStats.senders.drop(1).debounce(SAVE_DELAY_MS).collect { storage.saveSenders(it.values) } }
        scope.launch { people.people.drop(1).collect { storage.savePeople(it) } }
        scope.launch { people.log.drop(1).debounce(SAVE_DELAY_MS).collect { storage.savePeopleLog(it) } }
        scope.launch { ruleManager.rules.collect { bundleNotifier.sync(it) } }
        scope.launch { settings.maxSaved.collect { ruleManager.trimHistories(it) } }
        scope.launch {
            // Check soon after startup (once the grace period is over), then regularly while running.
            delay(WatchdogPolicy.STARTUP_GRACE_MS + 5_000)
            while (isActive) {
                watchdog.check()
                delay(WATCHDOG_INTERVAL_MS)
            }
        }
        scope.launch {
            while (isActive) {
                refreshSystemVibrations()
                delay(VIBRATION_POLL_MS)
            }
        }
        scope.launch {
            // Catch up on deliveries missed while the app wasn't running, then keep the alarm set.
            deliverDueDigests()
            ruleManager.rules
                .map { rules -> rules.filter { it.isDigest }.flatMap { it.deliveryTimes }.toSet() }
                .distinctUntilChanged()
                .collect { scheduleNextDigest(it) }
        }
    }

    /** Looks for an update if it's time (rate-limited inside the updater); called with the watchdog. */
    fun checkForUpdate() {
        scope.launch { updater.check() }
    }

    /** Pulls Android's own vibration history into the log, if the DUMP permission was granted. */
    suspend fun refreshSystemVibrations() {
        val events = withContext(Dispatchers.IO) {
            val dump = systemVibrations.dump() ?: return@withContext null
            lastVibrationDump = dump
            systemVibrations.parse(dump)
        } ?: return
        vibrationLog.add(events)
    }

    /** Releases digest bundles whose delivery time passed since the last check, and re-arms the alarm. */
    fun deliverDueDigests() {
        val prefs = getSharedPreferences("digests", MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val last = prefs.getLong(KEY_LAST_CHECK, now)
        val rules = ruleManager.rules.value
        val due = rules.filter { it.isDigest && Delivery.dueBetween(it.deliveryTimes, last, now) }.mapTo(HashSet()) { it.id }
        if (due.isNotEmpty()) ruleManager.release(due)
        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
        scheduleNextDigest(rules.filter { it.isDigest }.flatMap { it.deliveryTimes }.toSet())
    }

    private fun scheduleNextDigest(times: Set<Int>) {
        val alarms = getSystemService(AlarmManager::class.java)
        val pending = PendingIntent.getBroadcast(
            this, 0, Intent(this, DigestReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val next = Delivery.nextAfter(times, System.currentTimeMillis())
        // Inexact, so no special alarm permission is needed; digests may arrive a few minutes late.
        if (next == null) alarms.cancel(pending) else alarms.setWindow(AlarmManager.RTC_WAKEUP, next, DIGEST_WINDOW_MS, pending)
    }

    /** Posts "haven't heard from" reminders that are due (checked with the watchdog, every ~15 min). */
    fun checkReminders() {
        val prefs = getSharedPreferences("reminders", MODE_PRIVATE)
        val last = prefs.all.mapNotNull { (k, v) -> (v as? Long)?.let { k to it } }.toMap()
        val now = System.currentTimeMillis()
        Reminders.due(people.people.value, senderStats.senders.value.values, last, now).forEach { (person, days) ->
            alerter.reminder(person.id, person.name, days)
            prefs.edit().putLong(person.id, now).apply()
        }
        // Best friends who've gone quiet: warn once per quiet spell.
        val fading = getSharedPreferences("fading", MODE_PRIVATE)
        val today = SenderStats.dayOf(now)
        val senders = senderStats.senders.value.values
        people.people.value.filter { it.favorite }.forEach { p ->
            val keys = p.aliases.mapTo(HashSet()) { it.key }
            val trend = Friendship.trend(senders.filter { Alias.keyOf(it.packageName, it.sender) in keys }, today)
            val warned = fading.getBoolean(p.id, false)
            if (trend.fading && !warned) {
                alerter.fading(p.id, p.name, trend.recent, trend.usual.toInt())
                fading.edit().putBoolean(p.id, true).apply()
            } else if (!trend.fading && warned) {
                fading.edit().remove(p.id).apply()
            }
        }
    }

    /** Builds and posts the daily recap, then arms the next one. */
    fun sendRecap() {
        if (settings.recapEnabled.value) {
            val today = SenderStats.dayOf(System.currentTimeMillis())
            val dayStart = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis
            val recap = Recap.build(
                ruleManager.recent.value, senderStats.senders.value.values, people.people.value,
                VibrationLog.timeline(vibrationLog.events.value), dayStart, today,
            )
            val lines = buildList {
                if (recap.hidden + recap.bundled == 0) add(getString(R.string.recap_quiet))
                else add(getString(R.string.recap_filtered, recap.hidden, recap.bundled))
                recap.topFilteredApp?.let { (app, n) -> add(getString(R.string.recap_top_app, app, n)) }
                if (recap.topPeople.isNotEmpty()) {
                    add(getString(R.string.recap_top_people, recap.topPeople.joinToString(", ") { (name, n) -> "$name $n" }))
                }
                if (recap.ghosts > 0) add(resources.getQuantityString(R.plurals.recap_ghosts, recap.ghosts, recap.ghosts))
            }
            alerter.recap(lines)
        }
        scheduleRecap()
    }

    fun scheduleRecap() {
        val alarms = getSystemService(AlarmManager::class.java)
        val pending = PendingIntent.getBroadcast(
            this, 2, Intent(this, RecapReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (!settings.recapEnabled.value) {
            alarms.cancel(pending)
            return
        }
        val next = Delivery.nextAfter(listOf(settings.recapMinute.value), System.currentTimeMillis()) ?: return
        alarms.setWindow(AlarmManager.RTC_WAKEUP, next, DIGEST_WINDOW_MS, pending)
    }

    /** Folder for people's contact photos. */
    /** Raw conversation updates from chat apps, for looking into edits and unsends (see [com.notiregx.app.data.ConversationJournal]). */
    val conversationJournal by lazy { com.notiregx.app.data.ConversationJournal(filesDir) }

    fun loadConversations() = storage.loadConversations()

    private val conversationsSaving = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Saves the listener's conversations a moment after they change (once per burst of posts). */
    fun conversationsChanged(tracker: com.notiregx.app.model.ConversationTracker) {
        if (!conversationsSaving.compareAndSet(false, true)) return
        scope.launch {
            delay(SAVE_DELAY_MS)
            conversationsSaving.set(false)
            storage.saveConversations(tracker.export())
        }
    }

    val photoDir: File get() = File(filesDir, "people").apply { mkdirs() }

    fun photoFile(personId: String) = File(photoDir, "$personId.jpg")

    /** Rules for best friends, added after the user's own so they win. */
    fun friendRules(): List<Rule> = PeopleBook.friendRules(people.people.value, settings.friendMode.value)

    fun exportRules(): String = storage.exportRules(ruleManager.rules.value)

    /** Returns how many rules were added; throws if [json] isn't an export. */
    fun importRules(json: String): Int = ruleManager.import(storage.importRules(json))

    fun restore(n: Notification) = alerter.restore(n, contentIntents.get(n.id))

    private companion object {
        const val KEY_LAST_CHECK = "last_check"
        const val DIGEST_WINDOW_MS = 5 * 60_000L
        const val SAVE_DELAY_MS = 2_000L
        const val WATCHDOG_INTERVAL_MS = 5 * 60_000L

        /** Android keeps only a few dozen recent vibrations, so check often enough not to miss any. */
        const val VIBRATION_POLL_MS = 2 * 60_000L
    }
}

data class MuteStatus(val mutedChannels: Int = 0, val error: String? = null)
