package com.notiregx.app.service

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class JournalDumpTest {
    private fun dump(vararg args: String, old: String? = null, current: String? = null): String {
        val service = Robolectric.buildService(NotiListenerService::class.java).get()
        val dir = service.filesDir
        File(dir, "conversations.old.jsonl").delete()
        File(dir, "conversations.jsonl").delete()
        if (old != null) File(dir, "conversations.old.jsonl").writeText(old)
        if (current != null) File(dir, "conversations.jsonl").writeText(current)
        val out = StringWriter()
        PrintWriter(out).use { service.dump(null, it, arrayOf(*args)) }
        return out.toString()
    }

    @Test
    fun journalArgumentPrintsOldThenCurrent() {
        assertEquals("{\"a\":1}\n{\"a\":2}\n", dump("journal", old = "{\"a\":1}\n", current = "{\"a\":2}\n"))
    }

    @Test
    fun onlyCurrentFilePresent() {
        assertEquals("{\"a\":2}\n", dump("journal", current = "{\"a\":2}\n"))
    }

    @Test
    fun withoutJournalArgumentNothingOfItIsPrinted() {
        val text = dump("other", old = "SECRET-OLD\n", current = "SECRET-NEW\n")
        assertEquals(false, text.contains("SECRET"))
    }
}
