package com.notiregx.app.data

import com.notiregx.app.model.ChatMessage
import com.notiregx.app.model.ConversationTracker
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What chat apps actually post, one JSON object per line: every conversation notification as it
 * arrived (each message's sender, text and time) and what NotiRegX made of it (new, edited,
 * unsent). It stays on the phone, in the app's own files, and exists so that edits and unsends
 * that go wrong can be looked at and replayed in tests instead of guessed at.
 *
 * Line shapes (format 1):
 *   {"v":1,"at":<post time>,"key":"<notification key>","pkg":"<app>",
 *    "msgs":[{"me":<own message?>,"from":"<sender>","text":"<text>","time":<message time>}],
 *    "fresh":["<text>"],"edited":[["<before>","<after>"]],"unsent":["<text>"]}
 *
 * The file keeps roughly the last [MAX_BYTES]; the older half moves to conversations.old.jsonl.
 * From a computer: adb shell dumpsys activity service com.notiregx.app/.service.NotiListenerService journal
 */
class ConversationJournal(private val dir: File) {
    private val file get() = File(dir, "conversations.jsonl")
    private val oldFile get() = File(dir, "conversations.old.jsonl")

    /** Writes conversations.old.jsonl (if present), then conversations.jsonl, as they are on disk. */
    @Synchronized
    fun dumpTo(out: java.io.Writer) {
        for (f in listOf(oldFile, file)) {
            if (f.exists()) f.bufferedReader().use { it.copyTo(out) }
        }
        out.flush()
    }

    @Synchronized
    fun log(key: String, packageName: String, postedAt: Long, messages: List<ChatMessage>, update: ConversationTracker.Update) {
        val line = JSONObject()
            .put("v", 1)
            .put("at", postedAt)
            .put("key", key)
            .put("pkg", packageName)
            .put("msgs", JSONArray().apply {
                messages.forEach { m ->
                    put(JSONObject().put("me", m.fromMe).put("from", m.notification.title).put("text", m.notification.text).put("time", m.time))
                }
            })
            .put("fresh", JSONArray(update.fresh.map { it.notification.text }))
            .put("edited", JSONArray(update.edited.map { JSONArray(listOf(it.before.text, it.now.notification.text)) }))
            .put("unsent", JSONArray(update.deleted.map { it.text }))
        try {
            val f = file
            if (f.length() > MAX_BYTES) f.renameTo(oldFile)
            f.appendText(line.toString() + "\n")
        } catch (e: java.io.IOException) {
            // A journal that can't be written isn't worth breaking filtering over.
        }
    }

    companion object {
        const val MAX_BYTES = 1_000_000L
    }
}
