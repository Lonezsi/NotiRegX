package com.notiregx.app.model

/** One message inside a chat app's conversation notification. */
data class ChatMessage(
    /** Unique within one post of the conversation: sender, text and which repeat of that line it is. */
    val id: String,
    val notification: Notification,
    /** The user's own reply, shown in the conversation; never filtered and never a reason to keep it. */
    val fromMe: Boolean,
    /** The time the chat app gave the message itself, or 0 if it gave none. */
    val time: Long = 0,
)

/**
 * Chat apps keep one notification per conversation and add each new message to it. Filtering the
 * whole notification because its newest line matched (say, "Reacted ❤️ to your message") would
 * also remove the friend's real messages, so each message is decided on its own and the
 * notification only goes away when everything in it from other people is filtered.
 *
 * Each time the app re-posts the conversation, the new list of messages is lined up against the
 * one before it, the way a text diff lines up two files (longest common subsequence of sender,
 * text and whose it is). That keeps repeated lines ("ok", "haha") apart, and tells the cases apart:
 *
 *  - gone from the top, before the first message still there: the app trimmed old ones, nothing more;
 *  - new at the bottom: new messages;
 *  - one gone and one from the same sender in its place: an edit. At the bottom it could also be
 *    the last message unsent and a new one sent, so there it's an edit only if the app kept the
 *    message's time or the text reads like a changed version of the old one ([looksEdited]).
 *    With nothing else lined up, only the same time makes an edit, and a lone identical message
 *    with a later time is new;
 *  - a reaction that goes was taken back, and a line with no text can't be told apart: neither is
 *    an unsend;
 *  - gone with nothing in its place: unsent.
 */
class ConversationTracker(private val maxConversations: Int = 300, initial: List<Saved> = emptyList()) {
    /** One conversation as it's saved between restarts, so a restart doesn't forget what was decided. */
    class Saved(val key: String, val restamps: Boolean, val messages: List<Known>)

    /** A message as last seen, with the decision made for it (null: not decided yet). */
    class Known(
        val sender: String,
        val text: String,
        val fromMe: Boolean,
        val time: Long,
        var action: Action?,
        var notification: Notification?,
    ) {
        fun sameAs(m: ChatMessage) = fromMe == m.fromMe && sender == m.notification.title && text == m.notification.text
    }

    /** [restamps]: the app gives every message a new time on each post, so times say nothing. */
    private class Conversation(var messages: List<Known>, var ids: List<String>, var restamps: Boolean = false)

    private val conversations = object : LinkedHashMap<String, Conversation>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Conversation>?) = size > maxConversations
    }

    init {
        initial.forEach { conversations[it.key] = Conversation(it.messages, List(it.messages.size) { "" }, it.restamps) }
    }

    /** Everything known, oldest conversation first, for saving. */
    @Synchronized
    fun export(): List<Saved> = conversations.map { (k, c) ->
        // copies: the saved ones are written out on another thread while decisions go on here
        Saved(k, c.restamps, c.messages.map { Known(it.sender, it.text, it.fromMe, it.time, it.action, it.notification) })
    }

    /** A message the sender changed: what it said [before], and the message it is [now]. */
    class Edit(val before: Notification, val now: ChatMessage)

    /**
     * [fresh]: messages (from other people) not decided yet. [deleted]: messages the sender
     * unsent. [edited]: messages the sender changed. See the class comment for how they're told apart.
     */
    class Update(val fresh: List<ChatMessage>, val deleted: List<Notification>, val edited: List<Edit> = emptyList())

    @Synchronized
    fun update(key: String, messages: List<ChatMessage>): Update {
        val previous = conversations[key]
        val old = previous?.messages.orEmpty()
        var pairs = align(old, messages)
        // A lone message that matches an old one but has a later time is the same line sent again
        // after the notification was cleared, not a re-post: it's new, and says nothing about restamping.
        if (pairs.size == 1 && messages.size == 1 && previous?.restamps != true) {
            val before = old[pairs[0].first].time
            if (before > 0 && messages[0].time > before) pairs = emptyList()
        }
        // Learned from the messages that lined up: if any of them changed time, the app re-stamps.
        val restamps = previous?.restamps == true ||
            pairs.any { (o, n) -> old[o].time > 0 && messages[n].time > 0 && old[o].time != messages[n].time }
        fun sameStamp(before: Known, m: ChatMessage) = !restamps && before.time > 0 && m.time == before.time
        val now = arrayOfNulls<Known>(messages.size)
        pairs.forEach { (o, n) -> now[n] = old[o] }

        val fresh = ArrayList<ChatMessage>()
        val deleted = ArrayList<Notification>()
        val edits = ArrayList<Edit>()
        // Walk the gaps between lined-up messages: the leading gap (before the first match), the
        // ones between matches, and the trailing one.
        val bounds = listOf(-1 to -1) + pairs + listOf(old.size to messages.size)
        for (g in 0 until bounds.size - 1) {
            val (o0, n0) = bounds[g]
            val (o1, n1) = bounds[g + 1]
            val gone = (o0 + 1 until o1).map { old[it] }.filter { !it.fromMe }
            val came = (n0 + 1 until n1).filter { !messages[it].fromMe }
            if (old.isEmpty()) {
                came.forEach { fresh += messages[it] }
                continue
            }
            // Above the first message that stayed, what's gone was trimmed off the top, not unsent.
            // (The top one can still have been edited, which pairs up below.)
            val leading = g == 0 && pairs.isNotEmpty()
            // At the bottom, a vanished message and a new one may be an unsend and a new message.
            val trailing = g == bounds.size - 2
            val taken = HashSet<Int>()
            for (before in gone) {
                val match = came.firstOrNull { i ->
                    i !in taken && messages[i].notification.title == before.sender && !isPlaceholder(messages[i].notification.text) &&
                        (!trailing || sameStamp(before, messages[i]) ||
                            (pairs.isNotEmpty() && looksEdited(before.text, messages[i].notification.text)))
                }
                if (match != null && before.notification != null) {
                    taken += match
                    edits += Edit(before.notification!!, messages[match])
                    now[match] = Known(before.sender, messages[match].notification.text, false, messages[match].time, before.action, messages[match].notification)
                } else if (before.notification != null && pairs.isNotEmpty() && !leading && !isPlaceholder(before.text) && !isReaction(before.text)) {
                    // (With nothing lined up at all, a whole new list means the app started the
                    // conversation over, not that everything was unsent.)
                    deleted += before.notification!!
                }
            }
            came.filter { it !in taken }.forEach { fresh += messages[it] }
        }

        conversations[key] = Conversation(
            messages.mapIndexed { i, m ->
                now[i] ?: Known(m.notification.title, m.notification.text, m.fromMe, m.time, null, m.notification)
            },
            messages.map { it.id },
            restamps,
        )
        return Update(fresh, deleted, edits)
    }

    private fun align(old: List<Known>, new: List<ChatMessage>): List<Pair<Int, Int>> {
        // Longest common subsequence, then read the pairs back.
        val n = old.size
        val m = new.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            dp[i][j] = if (old[i].sameAs(new[j])) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        }
        val pairs = ArrayList<Pair<Int, Int>>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                old[i].sameAs(new[j]) -> { pairs += i to j; i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> i++
                else -> j++
            }
        }
        return pairs
    }

    fun unseen(key: String, messages: List<ChatMessage>): List<ChatMessage> = update(key, messages).fresh

    /** Notes the decision for message [messageId] of the last [update] of [key]. */
    @Synchronized
    fun record(key: String, messageId: String, action: Action, notification: Notification? = null) {
        val c = conversations.getOrPut(key) { Conversation(emptyList(), emptyList()) }
        val i = c.ids.indexOf(messageId)
        if (i >= 0) {
            c.messages[i].action = action
            c.messages[i].notification = notification ?: c.messages[i].notification
        } else {
            val n = notification
            c.messages = c.messages + Known(n?.title.orEmpty(), n?.text.orEmpty(), false, 0, action, n)
            c.ids = c.ids + messageId
        }
    }

    /** Whether the whole conversation notification can go: every message in it from others is filtered. */
    @Synchronized
    fun allFiltered(key: String): Boolean {
        val theirs = conversations[key]?.messages?.filter { !it.fromMe } ?: return false
        return theirs.isNotEmpty() && theirs.all { it.action != null && it.action != Action.PASS }
    }

    /** Whether [key] is a conversation decided message by message. */
    @Synchronized
    fun knows(key: String): Boolean = key in conversations

    @Synchronized
    fun forget(key: String) {
        conversations.remove(key)
    }

    companion object {
        private val REACTION = Regex("^(Reacted .+ to |Liked a message|Reacted to your message)", RegexOption.IGNORE_CASE)

        /** A reaction line ("Reacted 😆 to your message: …"): when it goes, the reaction was taken back, not a message unsent. */
        fun isReaction(text: String) = REACTION.containsMatchIn(text)

        /** No text of its own (a photo or sticker shown as nothing): can't be told apart, so never an edit or unsend. */
        fun isPlaceholder(text: String) = text.isBlank()

        /**
         * Whether [after] reads like [before] changed (a typo fixed, a word or "?" added), not another
         * message: they share most of their start or end, or few letters differ.
         */
        fun looksEdited(before: String, after: String): Boolean {
            val a = before.trim().lowercase()
            val b = after.trim().lowercase()
            if (a.isEmpty() || b.isEmpty()) return false
            if (a.startsWith(b) || b.startsWith(a) || a.endsWith(b) || b.endsWith(a)) return true
            val shorter = minOf(a.length, b.length)
            val prefix = a.zip(b).takeWhile { (x, y) -> x == y }.size
            val suffix = a.reversed().zip(b.reversed()).takeWhile { (x, y) -> x == y }.size
            if (minOf(prefix + suffix, shorter) >= shorter * 0.4 && shorter >= 4) return true
            return distance(a, b) <= maxOf(a.length, b.length) * 0.4
        }

        private fun distance(a: String, b: String): Int {
            var prev = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val cur = IntArray(b.length + 1)
                cur[0] = i
                for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = cur
            }
            return prev[b.length]
        }
    }
}
