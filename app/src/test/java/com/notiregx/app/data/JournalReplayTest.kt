package com.notiregx.app.data

import com.notiregx.app.model.ChatMessage
import com.notiregx.app.model.ConversationTracker
import com.notiregx.app.model.Notification
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Replays a conversation journal (format in [ConversationJournal]) through [ConversationTracker]
 * and lists the lines that look wrong. See README, "Reading the conversation journal".
 */
object JournalChecker {
    data class Finding(val line: Int, val key: String, val what: String)

    private fun cut(s: String) = if (s.length > 60) s.take(60) + "..." else s

    private fun strings(a: JSONArray) = (0 until a.length()).map { a.getString(it) }

    fun check(lines: List<String>): List<Finding> {
        val findings = ArrayList<Finding>()
        val tracker = ConversationTracker()
        val seen = HashMap<String, MutableSet<String>>()
        val unsentAt = HashMap<String, MutableMap<String, Int>>()
        for ((index, raw) in lines.withIndex()) {
            if (raw.isBlank()) continue
            val n = index + 1
            val obj = try { JSONObject(raw) } catch (e: Exception) { null }
            if (obj == null || obj.optInt("v") != 1 || !obj.has("key")) {
                findings += Finding(n, "?", "unreadable line")
                continue
            }
            val key = obj.getString("key")
            val pkg = obj.optString("pkg")
            val at = obj.optLong("at")
            val msgsJson = obj.optJSONArray("msgs") ?: JSONArray()
            val counts = HashMap<String, Int>()
            val msgs = (0 until msgsJson.length()).map { i ->
                val m = msgsJson.getJSONObject(i)
                val from = m.optString("from")
                val text = m.optString("text")
                val time = m.optLong("time")
                val line = "$from|${text.hashCode()}"
                val nth = counts.merge(line, 1, Int::plus)
                ChatMessage(
                    id = "$line|$nth",
                    notification = Notification(0, pkg, pkg, from, text, postedAt = if (time > 0) time else at),
                    fromMe = m.optBoolean("me"),
                    time = time,
                )
            }
            val recFresh = strings(obj.optJSONArray("fresh") ?: JSONArray())
            val recUnsent = strings(obj.optJSONArray("unsent") ?: JSONArray())
            val editedJson = obj.optJSONArray("edited") ?: JSONArray()
            val recEdited = (0 until editedJson.length()).map { editedJson.getJSONArray(it).getString(0) to editedJson.getJSONArray(it).getString(1) }
            fun flag(what: String) { findings += Finding(n, key, what) }

            val keySeen = seen.getOrPut(key) { HashSet() }
            val keyUnsent = unsentAt.getOrPut(key) { HashMap() }
            val firstOfKey = !tracker.knows(key)

            for (m in msgs) {
                if (m.fromMe) continue
                val gone = keyUnsent[m.notification.text] ?: continue
                flag("unsent on line $gone, back here: ${cut(m.notification.text)}")
                keyUnsent.remove(m.notification.text)
            }
            for ((before, after) in recEdited) {
                if (!ConversationTracker.looksEdited(before, after)) flag("edit barely overlaps: ${cut(before)} -> ${cut(after)}")
            }
            for (t in recFresh) {
                if (t in keySeen) flag("fresh but already seen in this conversation: ${cut(t)}")
            }
            for (t in recUnsent) {
                if (ConversationTracker.isReaction(t) || ConversationTracker.isPlaceholder(t)) flag("reaction/empty text marked unsent: ${cut(t)}")
            }
            for ((before, after) in recEdited) {
                for (t in listOf(before, after)) {
                    if (ConversationTracker.isReaction(t) || ConversationTracker.isPlaceholder(t)) flag("reaction/empty text marked edited: ${cut(t)}")
                }
            }

            val u = tracker.update(key, msgs)
            val repFresh = u.fresh.map { it.notification.text }
            val repEdited = u.edited.map { it.before.text to it.now.notification.text }
            val repUnsent = u.deleted.map { it.text }
            // The first line of a conversation is skipped: the phone's tracker may have known the
            // conversation from before the journal starts (saved state, rotated file).
            if (!firstOfKey && (repFresh != recFresh || repEdited != recEdited || repUnsent != recUnsent)) {
                flag("replay disagrees: recorded fresh=$recFresh edited=$recEdited unsent=$recUnsent, replay fresh=$repFresh edited=$repEdited unsent=$repUnsent")
            }

            msgs.filter { !it.fromMe }.forEach { keySeen += it.notification.text }
            recUnsent.forEach { keyUnsent[it] = n }
        }
        return findings
    }

    fun report(source: String, lineCount: Int, findings: List<Finding>): String {
        val sb = StringBuilder("Journal check of $source: $lineCount lines, ${findings.size} suspicious\n")
        if (findings.isEmpty()) sb.append("nothing suspicious\n")
        findings.forEach { sb.append("line ${it.line} [${it.key}]: ${it.what}\n") }
        return sb.toString()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class JournalReplayTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun msg(from: String, text: String, time: Long = 0, me: Boolean = false) =
        JSONObject().put("me", me).put("from", from).put("text", text).put("time", time)

    private fun line(key: String, msgs: List<JSONObject>, fresh: List<String> = emptyList(), edited: List<Pair<String, String>> = emptyList(), unsent: List<String> = emptyList()) =
        JSONObject().put("v", 1).put("at", 1000).put("key", key).put("pkg", "com.example.chat")
            .put("msgs", JSONArray(msgs))
            .put("fresh", JSONArray(fresh))
            .put("edited", JSONArray(edited.map { JSONArray(listOf(it.first, it.second)) }))
            .put("unsent", JSONArray(unsent))
            .toString()

    @Test
    fun replayTheJournal() {
        val path = System.getProperty("journal")
        assumeTrue("set -Pjournal=<path> to check a journal", !path.isNullOrBlank())
        val lines = File(path!!).readLines(Charsets.UTF_8)
        val text = JournalChecker.report(path, lines.size, JournalChecker.check(lines))
        val out = File(System.getProperty("journal.report") ?: "build/journal-report.txt")
        out.absoluteFile.parentFile?.mkdirs()
        out.writeText(text, Charsets.UTF_8)
        println("journal report: ${out.absolutePath}\n" + text.lineSequence().first())
    }

    @Test
    fun fixtureHitsEveryFlag() {
        val hi = msg("Anna", "hi")
        val x = msg("Anna", "x")
        val y = msg("Anna", "y")
        val z = msg("Anna", "z")
        val lines = listOf(
            line("A", listOf(hi, x, y), fresh = listOf("hi", "x", "y")), // 1: first of A (never flagged as disagreeing)
            line("A", listOf(x, y, msg("Anna", "w")), fresh = listOf("w")), // 2: hi trimmed off the top; replay agrees
            line("A", listOf(hi, x, y), unsent = listOf("hi")), // 3: hi unsent recorded
            line("A", listOf(hi, x, y, z), fresh = listOf("hi")), // 4: hi back (a) and fresh-already-seen (c)
            line("A", listOf(x, y, z), edited = listOf("see you at 5" to "bananas are yellow")), // 5: (b)
            line("A", listOf(x, y, z), unsent = listOf("Reacted ❤️ to your message", "")), // 6: (d)
            line("A", listOf(x, y, z), edited = listOf("" to "ok")), // 7: (d) edited
            line("A", listOf(x, y, z), fresh = listOf("nonsense")), // 8: (e)
            line("B", listOf(msg("Bob", "one")), fresh = listOf("other")), // 9: first of B, disagrees, not flagged
            line("C", listOf(msg("Cy", "a")), fresh = listOf("a")), // 10
            line("C", listOf(msg("Cy", "a"), msg("Cy", "b")), fresh = listOf("b")), // 11: clean
            "not json", // 12
        )
        val findings = JournalChecker.check(lines)
        fun has(n: Int, word: String) = findings.any { it.line == n && word in it.what }
        assertTrue(findings.toString(), has(4, "back here"))
        assertTrue(findings.toString(), has(4, "already seen"))
        assertTrue(findings.toString(), has(5, "barely overlaps"))
        assertTrue(findings.toString(), has(6, "marked unsent"))
        assertTrue(findings.toString(), has(7, "marked edited"))
        assertTrue(findings.toString(), has(8, "replay disagrees"))
        assertTrue(findings.toString(), has(12, "unreadable"))
        assertTrue(findings.toString(), findings.none { it.line in 9..11 })
        assertTrue(findings.toString(), findings.none { it.line in 1..2 })

        val report = JournalChecker.report("fixture", lines.size, findings)
        assertTrue(report, report.startsWith("Journal check of fixture: 12 lines, ${findings.size} suspicious"))
        assertTrue(report, "line 4 [A]: " in report)
        val f = tmp.newFile("journal-report.txt")
        f.writeText(report)
        assertEquals(report, f.readText())
    }

    @Test
    fun cleanJournalHasNoFindings() {
        val posts = listOf(
            listOf(msg("Anna", "hello", 1), msg("Anna", "see you tomorow", 2)),
            listOf(msg("Anna", "hello", 1), msg("Anna", "see you tomorrow", 2)),
            listOf(msg("Anna", "hello", 1), msg("Anna", "see you tomorrow", 2), msg("Anna", "lunch?", 3)),
            listOf(msg("Anna", "hello", 1), msg("Anna", "lunch?", 3), msg("Anna", "ok", 4)),
        )
        // Records what a separate tracker decides, so the fixture follows the tracker.
        val recorder = ConversationTracker()
        val lines = posts.map { p ->
            val msgs = p.mapIndexed { i, m ->
                ChatMessage("${m.getString("text")}|$i", Notification(0, "com.example.chat", "c", m.getString("from"), m.getString("text"), m.getLong("time")), false, m.getLong("time"))
            }
            val u = recorder.update("k", msgs)
            line("k", p, u.fresh.map { it.notification.text }, u.edited.map { it.before.text to it.now.notification.text }, u.deleted.map { it.text })
        }
        assertEquals(emptyList<JournalChecker.Finding>(), JournalChecker.check(lines))
    }
}
