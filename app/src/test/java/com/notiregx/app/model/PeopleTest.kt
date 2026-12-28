package com.notiregx.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeopleTest {
    private val messenger = "com.facebook.orca"
    private val snap = "com.snapchat.android"
    private val insta = "com.instagram.android"
    private var nextId = 1L

    private fun n(pkg: String, title: String, text: String = "hi") =
        Notification(nextId++, pkg, pkg, title, text, postedAt = nextId)

    private fun sender(pkg: String, name: String, total: Long) =
        SenderCount(pkg, pkg, name, total, emptyMap(), 0)

    @Test
    fun usernamesInDifferentAppsBelongToOnePerson() {
        val book = PeopleBook()
        val zeno = book.create("Zénó", listOf(Alias(messenger, "Messenger", "Zénó"), Alias(snap, "Snapchat", "zeno.k")))
        assertEquals(zeno.id, book.personFor(messenger, "zénó")?.id) // case-insensitive
        assertEquals(zeno.id, book.personFor(snap, "zeno.k")?.id)
        assertNull(book.personFor(insta, "Zénó")) // same name in another app isn't them until added
    }

    @Test
    fun aUsernameBelongsToOnlyOnePerson() {
        val book = PeopleBook()
        val a = book.create("A", listOf(Alias(messenger, "Messenger", "Sam")))
        val b = book.create("B", listOf(Alias(messenger, "Messenger", "Sam")))
        assertTrue(book.people.value.first { it.id == a.id }.aliases.isEmpty())
        assertEquals(b.id, book.personFor(messenger, "Sam")?.id)
    }

    @Test
    fun savesEveryNotificationFromAPersonUnlessTurnedOff() {
        val book = PeopleBook()
        val anna = book.create("Anna", listOf(Alias(messenger, "Messenger", "Anna")))
        book.record(n(messenger, "Anna", "one"))
        book.record(n(messenger, "Bob", "not her"))
        book.record(n(messenger, "Anna", "two"))
        assertEquals(listOf("two", "one"), book.log.value.map { it.notification.text })

        book.update(anna.id) { it.copy(saveAll = false) }
        book.record(n(messenger, "Anna", "three"))
        assertEquals(2, book.log.value.size)
    }

    @Test
    fun backfillFillsTheTimelineFromWhatIsAlreadyKnownOnce() {
        val book = PeopleBook()
        val anna = book.create("Anna", listOf(Alias(messenger, "Messenger", "Anna")))
        val old = listOf(n(messenger, "Anna", "old one"), n(messenger, "Bob", "not her"), n(messenger, "Anna", "old two"))
        book.backfill(anna.id, old)
        book.backfill(anna.id, old + old) // twice, and duplicated: still once each
        assertEquals(listOf("old two", "old one"), book.log.value.map { it.notification.text })
    }

    @Test
    fun mergeCombinesUsernamesTimelinesAndStars() {
        val book = PeopleBook()
        val a = book.create("Zénó", listOf(Alias(messenger, "Messenger", "Zénó")))
        val b = book.create("zeno.k", listOf(Alias(snap, "Snapchat", "zeno.k")))
        book.update(b.id) { it.copy(favorite = true) }
        book.record(n(snap, "zeno.k"))
        book.merge(a.id, listOf(b.id))
        val people = book.people.value
        assertEquals(1, people.size)
        assertEquals(2, people[0].aliases.size)
        assertTrue(people[0].favorite)
        assertEquals(a.id, book.log.value.single().personId)
    }

    @Test
    fun bestFriendsBeatTheUsersRules() {
        val book = PeopleBook()
        val anna = book.create("Anna", listOf(Alias(messenger, "Messenger", "Anna")))
        book.update(anna.id) { it.copy(favorite = true) }
        val manager = RuleManager(listOf(Rule(id = "h", name = "hide messenger", packageName = messenger)))

        val off = PeopleBook.friendRules(book.people.value, FriendMode.OFF)
        assertEquals(Action.HIDE, manager.process(n(messenger, "Anna"), 10, extraRules = off).action)

        val alert = PeopleBook.friendRules(book.people.value, FriendMode.ALERT)
        val d = manager.process(n(messenger, "ANNA"), 10, extraRules = alert)
        assertEquals(Action.PASS, d.action)
        assertEquals(RuleType.ALERT, d.rule?.type)
        assertEquals(Action.HIDE, manager.process(n(messenger, "Bob"), 10, extraRules = alert).action)
    }

    @Test
    fun suggestsMergingTheSameNameAcrossApps() {
        val senders = listOf(
            sender(messenger, "Zénó", 10),
            sender(snap, "zénó", 3),
            sender(insta, "my.account: Hedda Mayer", 7),
            sender(messenger, "Hedda Mayer", 2),
            sender(messenger, "Bob", 50), // only one app
        )
        val suggestions = PeopleBook.mergeSuggestions(senders, emptyList())
        assertEquals(2, suggestions.size)
        assertEquals(setOf("Zénó", "zénó"), suggestions[0].map { it.sender }.toSet())
        assertEquals(setOf(insta, messenger), suggestions[1].map { it.packageName }.toSet())

        // Once Zénó is a person, he's no longer suggested.
        val book = PeopleBook()
        book.create("Zénó", listOf(Alias(messenger, "Messenger", "Zénó")))
        assertFalse(PeopleBook.mergeSuggestions(senders, book.people.value).any { g -> g.any { it.sender == "zénó" } })
    }

    @Test
    fun displayNameDropsAccountPrefixesOnly() {
        assertEquals("Hedda Mayer", PeopleBook.displayName("it.is.me.jozsef: Hedda Mayer"))
        assertEquals("Mom said hi", PeopleBook.displayName("Family: Mom said hi"))
        assertEquals("Work chat: Anna", PeopleBook.displayName("Work chat: Anna"))
    }

    @Test
    fun tidyingUndoesWrongEditAndUnsendMarks() {
        fun n(text: String, t: Long) = Notification(t, "com.facebook.orca", "Messenger", "Anna", text, postedAt = t)
        val book = PeopleBook(
            listOf(Person(id = "p", name = "Anna")),
            listOf(
                PersonEntry("p", n("ok", 4), editedFrom = "a vonat megint késik húsz percet, nem is értem"),
                PersonEntry("p", n("aludj egy nagyot", 3), editedFrom = "aludj egy nagyor"),
                PersonEntry("p", n("Reacted 😆 to your message: see you", 2), deleted = true),
                PersonEntry("p", n("oops wrong chat", 1), deleted = true),
            ),
        )
        assertEquals(2, book.tidyMarks())
        val log = book.log.value.map { Triple(it.notification.text, it.deleted, it.editedFrom) }
        assertEquals(
            listOf(
                Triple("ok", false, null),
                Triple("a vonat megint késik húsz percet, nem is értem", true, null),
                Triple("aludj egy nagyot", false, "aludj egy nagyor"), // a real edit stays
                Triple("Reacted 😆 to your message: see you", false, null),
                Triple("oops wrong chat", true, null), // a real unsend stays
            ),
            log,
        )
        assertEquals(0, book.tidyMarks())
        assertUniqueIds(book)
    }

    private fun assertUniqueIds(book: PeopleBook) {
        val ids = book.log.value.map { it.notification.id }
        assertEquals("ids: $ids", ids.size, ids.toSet().size)
    }

    private fun entry(id: Long, text: String, deleted: Boolean = false, editedFrom: String? = null, person: String = "p") =
        PersonEntry(person, Notification(id, "com.facebook.orca", "Messenger", "Anna", text, postedAt = id), deleted, editedFrom)

    @Test
    fun anEditThenBackfillLeavesUniqueIds() {
        val book = PeopleBook()
        val anna = book.create("Anna", listOf(Alias("com.facebook.orca", "Messenger", "Anna")))
        val original = Notification(7, "com.facebook.orca", "Messenger", "Anna", "helo", postedAt = 100)
        book.record(original)
        book.markEdited(original, "hello")
        book.backfill(anna.id, listOf(original)) // Recent still holds the first version, same id
        assertUniqueIds(book)
        assertEquals(listOf(Pair("hello", "helo")), book.log.value.map { it.notification.text to it.editedFrom })
    }

    @Test
    fun loadDropsDuplicateIdsButKeepsUnsentHalves() {
        val book = PeopleBook(
            listOf(Person(id = "p", name = "Anna")),
            listOf(entry(5, "hello", editedFrom = "helo"), entry(5, "helo"), entry(4, "x"), entry(4, "y", deleted = true)),
        )
        assertUniqueIds(book)
        assertEquals(listOf("hello", "x", "y"), book.log.value.map { it.notification.text })
        assertTrue(book.log.value[2].deleted)
        assertTrue(book.log.value[2].notification.id < 0)
    }

    @Test
    fun idsStayUniqueWhateverTheLogHolds() {
        val random = kotlin.random.Random(7)
        repeat(300) {
            val log = List(random.nextInt(13)) {
                val id = 1L + random.nextInt(6)
                val deleted = random.nextInt(3) == 0
                entry(id, "t${random.nextInt(4)}", deleted = deleted, editedFrom = if (!deleted && random.nextBoolean()) "old" else null)
            }
            val book = PeopleBook(listOf(Person(id = "p", name = "Anna", aliases = listOf(Alias("com.facebook.orca", "Messenger", "Anna")))), log)
            assertUniqueIds(book)
            assertEquals(log.count { it.deleted }, book.log.value.count { it.deleted })
            val first = book.log.value.firstOrNull()?.notification
            if (first != null) book.markEdited(first, first.text + "!")
            book.backfill("p", log.map { it.notification })
            book.tidyMarks()
            assertUniqueIds(book)
        }
    }
}
