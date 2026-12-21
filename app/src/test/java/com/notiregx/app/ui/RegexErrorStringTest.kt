package com.notiregx.app.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.notiregx.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RegexErrorStringTest {
    private fun text() = ApplicationProvider.getApplicationContext<Context>()
        .getString(R.string.editor_regex_invalid, 1, "boom")

    @Test
    fun englishByDefault() = assertEquals("Invalid pattern at character 1: boom", text())

    @Test
    @Config(qualifiers = "hu")
    fun hungarian() {
        assertNotEquals("Invalid pattern at character 1: boom", text())
        assertTrue(text().contains("1") && text().contains("boom"))
    }
}
