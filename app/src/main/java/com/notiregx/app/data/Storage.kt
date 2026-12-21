package com.notiregx.app.data

import android.util.AtomicFile
import android.util.Log
import com.notiregx.app.model.Action
import com.notiregx.app.model.Alias
import com.notiregx.app.model.Bundle
import com.notiregx.app.model.ChatScope
import com.notiregx.app.model.ConversationTracker
import com.notiregx.app.model.Person
import com.notiregx.app.model.PersonEntry
import com.notiregx.app.model.Interaction
import com.notiregx.app.model.Outcome
import com.notiregx.app.model.SenderCount
import com.notiregx.app.model.Burst
import com.notiregx.app.model.LoggedNotification
import com.notiregx.app.model.MatchField
import com.notiregx.app.model.Notification
import com.notiregx.app.model.Rule
import com.notiregx.app.model.RuleType
import com.notiregx.app.model.Schedule
import com.notiregx.app.model.VibrationEvent
import com.notiregx.app.model.VibrationSource
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/** Persists rules (with histories and bundles), the Recent log and the vibration log as JSON files. */
class Storage(dir: File) {
    private val rulesFile = File(dir, "rules.json")
    private val recentFile = File(dir, "recent.json")
    private val vibrationsFile = File(dir, "vibrations.json")
    private val interactionsFile = File(dir, "interactions.json")
    private val sendersFile = File(dir, "senders.json")
    private val peopleFile = File(dir, "people.json")
    private val peopleLogFile = File(dir, "people_log.json")
    private val conversationsFile = File(dir, "conversations.json")
    private val writer = Executors.newSingleThreadExecutor()

    fun loadRules(): List<Rule> = read(rulesFile, "rules", ::ruleFromJson)

    fun saveRules(rules: List<Rule>) = write(rulesFile, "rules", rules.map { ruleToJson(it, includeData = true) })

    /** Rule configurations (no history) as a shareable JSON document. */
    fun exportRules(rules: List<Rule>): String =
        JSONObject().put("app", "NotiRegX").put("version", 1)
            .put("rules", JSONArray(rules.map { ruleToJson(it, includeData = false) }))
            .toString(2)

    /** Parses an exported document; throws if it isn't one. */
    fun importRules(json: String): List<Rule> =
        JSONObject(json).getJSONArray("rules").objects().map(::ruleFromJson)

    fun loadRecent(): List<LoggedNotification> = read(recentFile, "recent", ::loggedFromJson)

    fun saveRecent(recent: List<LoggedNotification>) = write(recentFile, "recent", recent.map(::loggedToJson))

    fun loadVibrations(): List<VibrationEvent> = read(vibrationsFile, "vibrations", ::vibrationFromJson)

    fun saveVibrations(events: List<VibrationEvent>) = write(vibrationsFile, "vibrations", events.map(::vibrationToJson))

    fun loadInteractions(): List<Interaction> = read(interactionsFile, "interactions") { o ->
        Interaction(notificationFromJson(o.getJSONObject("notification")), enumOr(o.optString("outcome"), Outcome.DISMISSED), o.optLong("time"))
    }

    fun saveInteractions(events: List<Interaction>) = write(interactionsFile, "interactions", events.map {
        JSONObject().put("notification", notificationToJson(it.notification)).put("outcome", it.outcome.name).put("time", it.time)
    })

    fun loadSenders(): List<SenderCount> = read(sendersFile, "senders") { o ->
        val days = o.optJSONObject("days")
        SenderCount(
            packageName = o.getString("packageName"),
            appName = o.optString("appName"),
            sender = o.getString("sender"),
            total = o.optLong("total"),
            days = days?.keys()?.asSequence()?.associate { it.toInt() to days.getInt(it) }.orEmpty(),
            lastSeen = o.optLong("lastSeen"),
        ).let { s ->
            // Older saves had no weekly totals: start them from the daily ones.
            val weeks = o.optJSONObject("weeks")?.let { w -> w.keys().asSequence().associate { it.toInt() to w.getInt(it) } }
            if (weeks != null) s.copy(weeks = weeks) else s
        }
    }

    fun saveSenders(senders: Collection<SenderCount>) = write(sendersFile, "senders", senders.map { s ->
        JSONObject()
            .put("packageName", s.packageName)
            .put("appName", s.appName)
            .put("sender", s.sender)
            .put("total", s.total)
            .put("days", JSONObject().apply { s.days.forEach { (d, c) -> put(d.toString(), c) } })
            .put("lastSeen", s.lastSeen)
            .put("weeks", JSONObject().apply { s.weeks.forEach { (w, c) -> put(w.toString(), c) } })
    })

    fun loadPeople(): List<Person> = read(peopleFile, "people") { o ->
        Person(
            id = o.getString("id"),
            name = o.getString("name"),
            aliases = o.optJSONArray("aliases")?.objects()?.map {
                Alias(it.getString("packageName"), it.optString("appName"), it.getString("sender"))
            }.orEmpty(),
            favorite = o.optBoolean("favorite"),
            saveAll = o.optBoolean("saveAll", true),
            contactName = o.stringOrNull("contactName"),
            hasPhoto = o.optBoolean("hasPhoto"),
            remindAfterDays = if (o.isNull("remindAfterDays") || !o.has("remindAfterDays")) null else o.getInt("remindAfterDays"),
            createdAt = o.optLong("createdAt", System.currentTimeMillis()),
        )
    }

    fun savePeople(people: List<Person>) = write(peopleFile, "people", people.map { p ->
        JSONObject()
            .put("id", p.id)
            .put("name", p.name)
            .put("aliases", JSONArray(p.aliases.map {
                JSONObject().put("packageName", it.packageName).put("appName", it.appName).put("sender", it.sender)
            }))
            .put("favorite", p.favorite)
            .put("saveAll", p.saveAll)
            .put("contactName", p.contactName ?: JSONObject.NULL)
            .put("hasPhoto", p.hasPhoto)
            .put("remindAfterDays", p.remindAfterDays ?: JSONObject.NULL)
            .put("createdAt", p.createdAt)
    })

    fun loadPeopleLog(): List<PersonEntry> = read(peopleLogFile, "entries") { o ->
        PersonEntry(
            o.getString("personId"), notificationFromJson(o.getJSONObject("notification")), o.optBoolean("deleted"),
            o.optString("editedFrom").takeIf { o.has("editedFrom") && !o.isNull("editedFrom") },
        )
    }

    fun savePeopleLog(entries: List<PersonEntry>) = write(peopleLogFile, "entries", entries.map {
        JSONObject().put("personId", it.personId).put("notification", notificationToJson(it.notification)).put("deleted", it.deleted)
            .put("editedFrom", it.editedFrom ?: JSONObject.NULL)
    })

    /** Chat conversations as last seen, message by message, with what was decided for each. */
    fun loadConversations(): List<ConversationTracker.Saved> = read(conversationsFile, "conversations") { o ->
        ConversationTracker.Saved(
            o.getString("key"), o.optBoolean("restamps"),
            o.getJSONArray("messages").objects().map { m ->
                ConversationTracker.Known(
                    m.getString("sender"), m.getString("text"), m.optBoolean("me"), m.optLong("time"),
                    m.stringOrNull("action")?.let { runCatching { Action.valueOf(it) }.getOrNull() },
                    m.optJSONObject("notification")?.let(::notificationFromJson),
                )
            },
        )
    }

    fun saveConversations(saved: List<ConversationTracker.Saved>) = write(conversationsFile, "conversations", saved.map { c ->
        JSONObject().put("key", c.key).put("restamps", c.restamps).put("messages", JSONArray(c.messages.map { m ->
            JSONObject().put("sender", m.sender).put("text", m.text).put("me", m.fromMe).put("time", m.time)
                .put("action", m.action?.name ?: JSONObject.NULL)
                .put("notification", m.notification?.let(::notificationToJson) ?: JSONObject.NULL)
        }))
    })

    private fun <T> read(file: File, key: String, parse: (JSONObject) -> T): List<T> {
        if (!file.exists()) return emptyList()
        val array = try {
            JSONObject(String(AtomicFile(file).readFully(), Charsets.UTF_8)).getJSONArray(key)
        } catch (e: Exception) {
            Log.e(TAG, "Could not read ${file.name}; keeping a copy and starting empty", e)
            keepCopy(file)
            return emptyList()
        }
        var skipped = 0
        val items = (0 until array.length()).mapNotNull { i ->
            try {
                parse(array.getJSONObject(i))
            } catch (e: Exception) {
                skipped++
                Log.w(TAG, "Skipping record $i in ${file.name}", e)
                null
            }
        }
        if (skipped > 0) {
            Log.w(TAG, "Skipped $skipped of ${array.length()} records in ${file.name}; kept a copy")
            keepCopy(file)
        }
        return items
    }

    private fun keepCopy(file: File) {
        runCatching { file.copyTo(File(file.path + ".corrupt"), overwrite = true) }
    }

    private fun write(file: File, key: String, items: List<JSONObject>) = writer.execute {
        val bytes = JSONObject().put("version", 1).put(key, JSONArray(items))
            .toString().toByteArray(Charsets.UTF_8)
        val atomic = AtomicFile(file)
        val out = atomic.startWrite()
        try {
            out.write(bytes)
            atomic.finishWrite(out)
        } catch (e: IOException) {
            atomic.failWrite(out)
            Log.e(TAG, "Could not save ${file.name}", e)
        }
    }

    private fun ruleToJson(r: Rule, includeData: Boolean): JSONObject = JSONObject()
        .put("id", r.id)
        .put("name", r.name)
        .put("regex", r.regex)
        .put("field", r.field.name)
        .put("packageName", r.packageName ?: JSONObject.NULL)
        .put("appName", r.appName ?: JSONObject.NULL)
        .put("invert", r.invert)
        .put("type", r.type.name)
        .put("description", r.description)
        .put("enabled", r.enabled)
        .put("debuzz", r.debuzz)
        .put("personId", r.personId ?: JSONObject.NULL)
        .put("chatScope", r.chatScope.name)
        .put("schedule", r.schedule?.let(::scheduleToJson) ?: JSONObject.NULL)
        .put("burst", r.burst?.let { JSONObject().put("count", it.count).put("windowMinutes", it.windowMinutes) } ?: JSONObject.NULL)
        .put("deliveryTimes", JSONArray(r.deliveryTimes))
        .apply {
            if (includeData) {
                put("createdAt", r.createdAt)
                put("hits", JSONArray(r.hits))
                put("totalCaught", r.totalCaught)
                put("history", JSONArray(r.history.map(::notificationToJson)))
                put("unseen", JSONArray(r.bundle.unseen))
                put("released", r.bundle.released)
            }
        }

    private fun scheduleToJson(s: Schedule) = JSONObject()
        .put("days", JSONArray(s.days.sorted()))
        .put("start", s.startMinute)
        .put("end", s.endMinute)

    private fun scheduleFromJson(o: JSONObject) = Schedule(
        days = o.getJSONArray("days").ints().toSet(),
        startMinute = o.getInt("start"),
        endMinute = o.getInt("end"),
    )

    private fun ruleFromJson(o: JSONObject) = Rule(
        id = o.getString("id"),
        name = o.getString("name"),
        regex = o.optString("regex"),
        field = enumOr(o.optString("field"), MatchField.ANY),
        packageName = o.stringOrNull("packageName"),
        appName = o.stringOrNull("appName"),
        invert = o.optBoolean("invert"),
        type = enumOr(o.optString("type"), RuleType.HIDE),
        description = o.optString("description"),
        enabled = o.optBoolean("enabled", true),
        debuzz = o.optBoolean("debuzz"),
        personId = o.stringOrNull("personId"),
        chatScope = enumOr(o.optString("chatScope"), ChatScope.ANY),
        schedule = o.optJSONObject("schedule")?.let(::scheduleFromJson),
        burst = o.optJSONObject("burst")?.let { Burst(it.getInt("count"), it.getInt("windowMinutes")) },
        deliveryTimes = o.optJSONArray("deliveryTimes")?.ints().orEmpty(),
        createdAt = o.optLong("createdAt", System.currentTimeMillis()),
        hits = o.optJSONArray("hits")?.longs().orEmpty(),
        // Older saves had no counter; the saved history is the best starting point.
        totalCaught = if (o.has("totalCaught")) o.getLong("totalCaught") else (o.optJSONArray("history")?.length() ?: 0).toLong(),
        history = o.optJSONArray("history")?.objects()?.map(::notificationFromJson).orEmpty(),
        bundle = Bundle(o.optJSONArray("unseen")?.longs().orEmpty(), o.optBoolean("released")),
    )

    private fun notificationToJson(n: Notification) = JSONObject()
        .put("id", n.id)
        .put("packageName", n.packageName)
        .put("appName", n.appName)
        .put("title", n.title)
        .put("text", n.text)
        .put("postedAt", n.postedAt)
        .put("url", n.url ?: JSONObject.NULL)
        .put("group", n.group ?: JSONObject.NULL)
        .put("personId", n.personId ?: JSONObject.NULL)

    private fun notificationFromJson(o: JSONObject) = Notification(
        id = o.getLong("id"),
        packageName = o.getString("packageName"),
        appName = o.optString("appName"),
        title = o.optString("title"),
        text = o.optString("text"),
        postedAt = o.optLong("postedAt"),
        url = o.stringOrNull("url"),
        group = o.stringOrNull("group"),
        personId = o.stringOrNull("personId"),
    )

    private fun loggedToJson(l: LoggedNotification) = JSONObject()
        .put("notification", notificationToJson(l.notification))
        .put("action", l.action.name)
        .put("ruleName", l.ruleName ?: JSONObject.NULL)
        .put("filtering", l.filtering)

    private fun loggedFromJson(o: JSONObject) = LoggedNotification(
        notification = notificationFromJson(o.getJSONObject("notification")),
        action = enumOr(o.optString("action"), Action.PASS),
        ruleName = o.stringOrNull("ruleName"),
        filtering = o.optBoolean("filtering", true),
    )

    private fun vibrationToJson(v: VibrationEvent) = JSONObject()
        .put("time", v.time)
        .put("packageName", v.packageName)
        .put("appName", v.appName)
        .put("source", v.source.name)
        .put("detail", v.detail)
        .put("usage", v.usage ?: JSONObject.NULL)
        .put("durationMs", v.durationMs ?: JSONObject.NULL)
        .put("viaNotification", v.viaNotification)

    private fun vibrationFromJson(o: JSONObject) = VibrationEvent(
        time = o.getLong("time"),
        packageName = o.getString("packageName"),
        appName = o.optString("appName"),
        source = enumOr(o.optString("source"), VibrationSource.NOTIFICATION),
        detail = o.optString("detail"),
        usage = o.stringOrNull("usage"),
        durationMs = if (o.isNull("durationMs")) null else o.optLong("durationMs"),
        // Older logs didn't store this; the reader labelled those "Notification".
        viaNotification = o.optBoolean("viaNotification", o.optString("detail") == "Notification"),
    )

    private inline fun <reified E : Enum<E>> enumOr(name: String, default: E): E =
        enumValues<E>().firstOrNull { it.name == name } ?: default

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    private fun JSONArray.ints() = (0 until length()).map { getInt(it) }

    private fun JSONArray.longs() = (0 until length()).map { getLong(it) }

    private fun JSONObject.stringOrNull(key: String) = if (!has(key) || isNull(key)) null else getString(key)

    private companion object {
        const val TAG = "NotiRegX.Storage"
    }
}
