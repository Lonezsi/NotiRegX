package com.notiregx.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationTest {
    private val hideReactions = listOf(Rule(id = "r", name = "reactions", regex = "Reacted", packageName = "com.facebook.orca"))

    /** A message as the reader makes it; [time] is the app's own time for it (0: none). */
    private fun msg(time: Long, text: String, fromMe: Boolean = false, sender: String = "Anna") = ChatMessage(
        id = "$sender|${text.hashCode()}",
        notification = Notification(0, "com.facebook.orca", "Messenger", if (fromMe) "Me" else sender, text, postedAt = time),
        fromMe = fromMe,
        time = time,
    )

    /** Gives repeated lines distinct ids within one post, as the reader does. */
    private fun post(vararg messages: ChatMessage): List<ChatMessage> {
        val seen = HashMap<String, Int>()
        return messages.map { m -> m.copy(id = m.id + "|" + seen.merge(m.id, 1, Int::plus)) }
    }

    /** Mimics the listener: decide each new message, then ask whether the whole notification can go. */
    private fun decide(tracker: ConversationTracker, manager: RuleManager, messages: List<ChatMessage>): Pair<List<Action>, Boolean> {
        val actions = tracker.update("chat", messages).fresh.map { m ->
            manager.process(m.notification, maxSaved = 100).action.also { tracker.record("chat", m.id, it, m.notification) }
        }
        return actions to tracker.allFiltered("chat")
    }

    /** Feeds [messages] as a post and records every new one as let through. */
    private fun ConversationTracker.seen(messages: List<ChatMessage>): ConversationTracker.Update =
        update("chat", messages).also { u -> u.fresh.forEach { record("chat", it.id, Action.PASS, it.notification) } }

    private fun ConversationTracker.Update.summary() = listOf(
        fresh.map { it.notification.text },
        edited.map { it.before.text + " -> " + it.now.notification.text },
        deleted.map { it.text },
    )

    private fun expect(update: ConversationTracker.Update, fresh: List<String> = emptyList(), edited: List<String> = emptyList(), unsent: List<String> = emptyList()) =
        assertEquals(listOf(fresh, edited, unsent), update.summary())

    // --- filtering message by message ---

    @Test
    fun aReactionInAConversationDoesNotRemoveTheRealMessages() {
        val tracker = ConversationTracker()
        val manager = RuleManager(hideReactions)

        val (first, removeFirst) = decide(tracker, manager, post(msg(1, "Hey!"), msg(2, "Are you coming tonight?")))
        assertEquals(listOf(Action.PASS, Action.PASS), first)
        assertFalse(removeFirst)

        val (second, removeSecond) = decide(
            tracker, manager,
            post(msg(1, "Hey!"), msg(2, "Are you coming tonight?"), msg(3, "Reacted ❤️ to your message")),
        )
        assertEquals(listOf(Action.HIDE), second) // only the new line is decided, and it's caught
        assertFalse(removeSecond) // the real messages keep the notification
        assertEquals(1, manager.rules.value[0].history.size)
    }

    @Test
    fun aConversationOfOnlyFilteredMessagesIsRemoved() {
        val (_, remove) = decide(ConversationTracker(), RuleManager(hideReactions), post(msg(1, "Reacted 😂 to your message")))
        assertTrue(remove)
    }

    @Test
    fun ownRepliesAreIgnoredBothWays() {
        val (actions, remove) = decide(
            ConversationTracker(), RuleManager(hideReactions),
            post(msg(1, "see you!", fromMe = true), msg(2, "Reacted 👍 to your message")),
        )
        assertEquals(listOf(Action.HIDE), actions) // my reply isn't run through the rules
        assertTrue(remove) // and doesn't keep the notification alive either
    }

    @Test
    fun messagesThatLeaveTheNotificationAreForgotten() {
        val tracker = ConversationTracker()
        val manager = RuleManager(hideReactions)
        decide(tracker, manager, post(msg(1, "Hey!"), msg(2, "Reacted ❤️ to your message")))
        // The app drops the old real message off the top: only the reaction is left.
        val (actions, remove) = decide(tracker, manager, post(msg(2, "Reacted ❤️ to your message")))
        assertTrue(actions.isEmpty())
        assertTrue(remove)
    }

    @Test
    fun repostsWithNothingNewDecideNothing() {
        val tracker = ConversationTracker()
        val manager = RuleManager(hideReactions)
        val messages = post(msg(1, "Hey!"))
        decide(tracker, manager, messages)
        assertTrue(decide(tracker, manager, messages).first.isEmpty())
        assertEquals(1, manager.recent.value.size)
    }

    // --- edits ---

    @Test
    fun anEditedMessageInTheMiddleIsAnEdit() {
        val t = ConversationTracker()
        t.seen(post(msg(1, "Hey!"), msg(2, "Are you coming tonight?"), msg(3, "Bring snacks")))
        val update = t.update("chat", post(msg(1, "Hey!"), msg(2, "Are you coming tomorrow?"), msg(3, "Bring snacks")))
        expect(update, edited = listOf("Are you coming tonight? -> Are you coming tomorrow?"))
        // the edited one is known now: a re-post with nothing new decides nothing
        expect(t.update("chat", post(msg(1, "Hey!"), msg(2, "Are you coming tomorrow?"), msg(3, "Bring snacks"))))
    }

    @Test
    fun editingTheLastMessageIsAnEdit() {
        val t = ConversationTracker()
        t.seen(post(msg(1, "Hey!"), msg(2, "see you at 5")))
        expect(t.update("chat", post(msg(1, "Hey!"), msg(2, "see you at 6"))), edited = listOf("see you at 5 -> see you at 6"))
    }

    @Test
    fun anEditKeepsTheDecisionOfTheOriginal() {
        val tracker = ConversationTracker()
        val manager = RuleManager(hideReactions)
        decide(tracker, manager, post(msg(1, "Reacted ❤️ to your message")))
        // the reaction line changes in place (a different emoji): still hidden, nothing new decided
        val (actions, remove) = decide(tracker, manager, post(msg(1, "Reacted 😂 to your message")))
        assertTrue(actions.isEmpty())
        assertTrue(remove)
    }

    @Test
    fun anEditedMessageEditedAgainIsTwoEdits() {
        val t = ConversationTracker()
        t.seen(post(msg(1, "a"), msg(2, "b"), msg(3, "c")))
        expect(t.update("chat", post(msg(1, "a"), msg(2, "b!"), msg(3, "c"))), edited = listOf("b -> b!"))
        expect(t.update("chat", post(msg(1, "a"), msg(2, "b!!"), msg(3, "c"))), edited = listOf("b! -> b!!"))
    }

    @Test
    fun anEditInAGroupOnlyPairsTheSameSender() {
        val t = ConversationTracker()
        t.seen(post(msg(1, "x", sender = "Anna"), msg(2, "y", sender = "Bob"), msg(3, "z", sender = "Anna")))
        // Bob's line vanished and Cecil's appeared in its place: not an edit
        val u = t.update("chat", post(msg(1, "x", sender = "Anna"), msg(4, "w", sender = "Cecil"), msg(3, "z", sender = "Anna")))
        expect(u, fresh = listOf("w"), unsent = listOf("y"))
    }

    // --- unsends ---

    @Test
    fun anUnsentMessageInTheMiddleIsUnsent() {
        val t = ConversationTracker()
        t.seen(post(msg(1, "Hey!"), msg(2, "oops wrong chat"), msg(3, "Bring snacks")))
        expect(t.update("chat", post(msg(1, "Hey!"), msg(3, "Bring snacks"))), unsent = listOf("oops wrong chat"))
    }

    @Test
    fun unsendingTheLastMessageIsUnsent() {
        val t = ConversationTracker()
        t.seen(post(msg(1, "Hey!"), msg(2, "oops")))
        expect(t.update("chat", post(msg(1, "Hey!"))), unsent = listOf("oops"))
    }

    @Test
    fun unsendingTheLastAndSendingAnotherIsNotAnEdit() {
        // The app keeps message times, so a different time means a different message.
        val t = ConversationTracker()
        t.seen(post(msg(1, "Hey!"), msg(2, "oops")))
        expect(t.update("chat", post(msg(1, "Hey!"), msg(9, "lunch?"))), fresh = listOf("lunch?"), unsent = listOf("oops"))
    }

    // --- trimming and repeats: the cases that used to come out wrong ---

    @Test
    fun oldMessagesDroppingOffTheTopAreNotUnsent() {
        val t = ConversationTracker()
        t.seen(post(msg(1, "a"), msg(2, "b"), msg(3, "c")))
        expect(t.update("chat", post(msg(2, "b"), msg(3, "c"), msg(4, "d"))), fresh = listOf("d"))
    }

    @Test
    fun aRepeatedLineDroppingOffTheTopDoesNotShiftTheOthers() {
        // "ok" twice; the first falls off the top. The second "ok" must stay the same message.
        val t = ConversationTracker()
        t.seen(post(msg(1, "ok"), msg(2, "hi"), msg(3, "ok")))
        expect(t.update("chat", post(msg(2, "hi"), msg(3, "ok"), msg(4, "bye"))), fresh = listOf("bye"))
    }

    @Test
    fun theSameLineSentAgainIsNew() {
        val t = ConversationTracker()
        t.seen(post(msg(1, "haha"), msg(2, "ok")))
        expect(t.update("chat", post(msg(1, "haha"), msg(2, "ok"), msg(3, "haha"))), fresh = listOf("haha"))
    }

    @Test
    fun aTrimmedTopAndANewMessageTogetherAreJustANewMessage() {
        val t = ConversationTracker()
        t.seen(post(msg(1, "a"), msg(2, "b")))
        // the app shows only the last message now, plus a new one
        expect(t.update("chat", post(msg(2, "b"), msg(3, "c"))), fresh = listOf("c"))
    }

    @Test
    fun aConversationThatStartsOverIsAllNewNotAllUnsent() {
        val t = ConversationTracker()
        t.seen(post(msg(1, "a"), msg(2, "b")))
        // the notification was cleared and comes back with only brand new messages
        expect(t.update("chat", post(msg(5, "c"), msg(6, "d"))), fresh = listOf("c", "d"))
    }

    @Test
    fun aWholeReplacementWithTheSameTimeIsAnEdit() {
        // a one-message conversation whose only message was edited
        val t = ConversationTracker()
        t.seen(post(msg(1, "helo")))
        expect(t.update("chat", post(msg(1, "hello"))), edited = listOf("helo -> hello"))
    }

    @Test
    fun aLoneMessageWithADifferentStampIsNewNotAnEdit() {
        val t = ConversationTracker()
        t.seen(post(msg(1, "ok")))
        // the notification was cleared; only the new message is posted, and it starts with the old text
        expect(t.update("chat", post(msg(5, "ok call me, I'm at the hospital"))), fresh = listOf("ok call me, I'm at the hospital"))
    }

    @Test
    fun aLoneRepeatWithALaterStampIsNew() {
        val t = ConversationTracker()
        t.seen(post(msg(1, "Hi"), msg(2, "Are you there?")))
        expect(t.update("chat", post(msg(9, "Are you there?"))), fresh = listOf("Are you there?"))
        // posted again unchanged: known now, and the app was not taken for one that restamps
        expect(t.update("chat", post(msg(9, "Are you there?"))))
    }

    @Test
    fun aDecisionIsNotInheritedByANewLoneMessage() {
        val tracker = ConversationTracker()
        val manager = RuleManager(listOf(Rule(id = "ok", name = "ok", regex = "^ok$", field = MatchField.TEXT, packageName = "com.facebook.orca")))
        assertEquals(listOf(Action.HIDE), decide(tracker, manager, post(msg(1, "ok"))).first)
        val (actions, remove) = decide(tracker, manager, post(msg(5, "ok call me, I'm at the hospital")))
        assertEquals(listOf(Action.PASS), actions)
        assertFalse(remove)
    }

    @Test
    fun aLoneMessageWithALaterStampIsAlwaysNew() {
        val random = kotlin.random.Random(42)
        repeat(300) {
            val old = "word${random.nextInt(50)} text"
            val new = when (random.nextInt(3)) {
                0 -> old
                1 -> "$old and more ${random.nextInt(9)}"
                else -> old.dropLast(1)
            }
            val oldTime = 1L + random.nextInt(1000)
            val t = ConversationTracker()
            t.seen(post(msg(oldTime, old)))
            expect(t.update("chat", post(msg(oldTime + 1 + random.nextInt(1000), new))), fresh = listOf(new))
        }
    }

    @Test
    fun ownRepliesInBetweenDoNotConfuseIt() {
        val t = ConversationTracker()
        t.seen(post(msg(1, "you there?"), msg(2, "yes", fromMe = true)))
        expect(t.update("chat", post(msg(1, "you there?"), msg(2, "yes", fromMe = true), msg(3, "cool"))), fresh = listOf("cool"))
        // my own message vanishing is nobody's unsend
        expect(t.update("chat", post(msg(1, "you there?"), msg(3, "cool"))))
    }

    // --- apps that give every message a new time on each post ---

    @Test
    fun anAppThatRestampsStillHasItsEditsFoundAndNothingDoubled() {
        val t = ConversationTracker()
        t.seen(post(msg(10, "a"), msg(11, "b")))
        // re-posted with new times and one new message: the old ones aren't new again
        expect(t.update("chat", post(msg(20, "a"), msg(21, "b"), msg(22, "c"))), fresh = listOf("c"))
        // the last one edited, times all new again: still an edit
        expect(t.update("chat", post(msg(30, "a"), msg(31, "b"), msg(32, "c!"))), edited = listOf("c -> c!"))
    }

    // --- restarts ---

    @Test
    fun aRestartRemembersConversations() {
        val before = ConversationTracker()
        val manager = RuleManager(hideReactions)
        decide(before, manager, post(msg(1, "Hey!"), msg(2, "Reacted ❤️ to your message")))

        val after = ConversationTracker(initial = before.export())
        val u = after.update("chat", post(msg(1, "Hey there!"), msg(2, "Reacted ❤️ to your message")))
        expect(u, edited = listOf("Hey! -> Hey there!")) // not two new messages
        assertFalse(after.allFiltered("chat"))
    }

    // --- cases shaped like real ones from the phone (made-up text) ---

    @Test
    fun realTypoFixesLookEdited() {
        listOf(
            "xou’re my favourite plant" to "you’re my favourite plant",
            "helo mi újság" to "hello mi újság",
            "Jössz holnap" to "Jössz holnap?",
            "Akkor szombaton a vacsora nálunk 🥳🥳" to "Akkor szombaton a vacsora nálunk 🥳🥳‼️‼️",
            "Szerintem a kék kabát jobban áll" to "Szerintem a kék kabát nagyon jól áll",
            "aludj egy nagyor" to "aludj egy nagyot",
            "i want pizzs" to "i want pizza",
            "ddig hozz egy esernyőt" to "addig hozz egy esernyőt",
            "Pénteken átjössz a könyvtárba!" to "Pénteken átjössz a könyvtárba?",
        ).forEach { (a, b) -> assertTrue("$a -> $b", ConversationTracker.looksEdited(a, b)) }
    }

    @Test
    fun anotherMessageDoesNotLookEdited() {
        assertFalse(ConversationTracker.looksEdited("a vonat megint késik húsz percet, nem is értem", "ok"))
        assertFalse(ConversationTracker.looksEdited("Sent you a reel", ""))
        assertFalse(ConversationTracker.looksEdited("oops", "lunch?"))
    }

    @Test
    fun theLastMessageReplacedByAnotherWithANewTimeIsAnUnsendAndANewMessage() {
        val t = ConversationTracker()
        t.seen(post(msg(1, "hi"), msg(2, "a vonat megint késik húsz percet, nem is értem")))
        expect(
            t.update("chat", post(msg(1, "hi"), msg(3, "ok"))),
            fresh = listOf("ok"), unsent = listOf("a vonat megint késik húsz percet, nem is értem"),
        )
    }

    @Test
    fun aTypoFixedInTheLastMessageIsAnEditEvenWithANewTime() {
        // in case the app stamps an edited message anew
        val t = ConversationTracker()
        t.seen(post(msg(1, "hi"), msg(2, "aludj egy nagyor")))
        expect(t.update("chat", post(msg(1, "hi"), msg(3, "aludj egy nagyot"))), edited = listOf("aludj egy nagyor -> aludj egy nagyot"))
    }

    @Test
    fun aReactionTakenBackIsNotAnUnsend() {
        val t = ConversationTracker()
        t.seen(post(msg(1, "sure"), msg(2, "Reacted 😆 to your message: see you"), msg(3, "what time?")))
        expect(t.update("chat", post(msg(1, "sure"), msg(3, "what time?"))))
    }

    @Test
    fun aLineWithNoTextIsNeverUnsentOrAnEdit() {
        val t = ConversationTracker()
        t.seen(post(msg(1, "Sent you a reel"), msg(2, ""), msg(3, "look")))
        expect(t.update("chat", post(msg(1, "Sent you a reel"), msg(3, "look"))))
        // and a line turning into nothing isn't an edit
        val u = ConversationTracker()
        u.seen(post(msg(1, "a"), msg(2, "Sent you a reel")))
        expect(u.update("chat", post(msg(1, "a"), msg(2, ""))), fresh = listOf(""), unsent = listOf("Sent you a reel"))
    }
}
