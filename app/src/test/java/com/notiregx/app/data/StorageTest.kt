package com.notiregx.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class StorageTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun rulesFile() = File(tmp.root, "rules.json")
    private fun corrupt() = File(tmp.root, "rules.json.corrupt")
    private fun good(id: String) = """{"id":"$id","name":"N$id","regex":"x"}"""
    private fun noName(id: String) = """{"id":"$id","regex":"y"}"""
    private fun doc(vararg items: String) = """{"version":1,"rules":[${items.joinToString(",")}]}"""

    @Test fun oneRuleWithoutNameKeepsTheOthers() {
        val text = doc(good("a"), noName("b"), good("c"))
        rulesFile().writeText(text)
        val rules = Storage(tmp.root).loadRules()
        assertEquals(listOf("Na", "Nc"), rules.map { it.name })
        assertTrue(corrupt().exists())
        assertEquals(text, corrupt().readText())
    }

    @Test fun cleanFileLeavesNoCorruptCopy() {
        rulesFile().writeText(doc(good("a"), good("b")))
        assertEquals(2, Storage(tmp.root).loadRules().size)
        assertFalse(corrupt().exists())
    }

    @Test fun unreadableFileStartsEmptyAndKeepsCopy() {
        rulesFile().writeText("not json")
        assertTrue(Storage(tmp.root).loadRules().isEmpty())
        assertTrue(corrupt().exists())
    }

    @Test fun missingFileIsEmpty() {
        assertTrue(Storage(tmp.root).loadRules().isEmpty())
        assertFalse(corrupt().exists())
    }

    @Test fun randomMixKeepsExactlyTheGoodOnes() {
        val random = Random(42)
        val storage = Storage(tmp.root)
        repeat(300) { round ->
            corrupt().delete()
            val goodIds = ArrayList<String>()
            var anyBad = false
            val items = (0 until random.nextInt(0, 9)).map { i ->
                val id = "r${round}_$i"
                if (random.nextDouble() < 0.3) {
                    anyBad = true
                    if (random.nextBoolean()) noName(id) else "5"
                } else {
                    goodIds += id
                    good(id)
                }
            }
            rulesFile().writeText(doc(*items.toTypedArray()))
            assertEquals(goodIds, storage.loadRules().map { it.id })
            assertEquals(anyBad, corrupt().exists())
        }
    }
}
