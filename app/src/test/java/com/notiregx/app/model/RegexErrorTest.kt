package com.notiregx.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class RegexErrorTest {
    @Test
    fun validPatternHasNoError() = assertNull(Rule.regexError("a"))

    @Test
    fun unclosedGroupPointsAtIndexOne() = assertEquals(1, Rule.regexError("(")!!.index)

    @Test
    fun errorIffPatternDoesNotCompile() {
        val rnd = Random(42)
        val chars = "a()[]{}*+?\\|^$."
        repeat(300) {
            val p = String(CharArray(rnd.nextInt(0, 8)) { chars[rnd.nextInt(chars.length)] })
            val err = Rule.regexError(p)
            assertEquals(p, Rule.compileOrNull(p) == null, err != null)
            if (err != null) {
                assertTrue(p, err.index in 0..p.length)
                assertTrue(p, err.description.isNotBlank())
            }
        }
    }
}
