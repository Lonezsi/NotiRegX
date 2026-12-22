package com.notiregx.app.data

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Every name in values/strings_*.xml must exist in each values-XX/ with the same placeholders. */
class TranslationsTest {
    private val placeholder = Regex("%(\\d+\\$)?[-#+ 0,(]*\\d*(\\.\\d+)?[a-zA-Z%]")

    private fun resDir(): File =
        listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

    /** name -> sorted placeholders ("plurals:name" for plurals, as the set over all items). */
    private fun read(file: File): Map<String, List<String>> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val out = mutableMapOf<String, List<String>>()
        val root = doc.documentElement.childNodes
        for (i in 0 until root.length) {
            val e = root.item(i) as? Element ?: continue
            if (e.getAttribute("translatable") == "false") continue
            val name = e.getAttribute("name")
            when (e.tagName) {
                "string" -> out[name] = ph(e.textContent)
                "plurals" -> out["plurals:$name"] =
                    ph(e.getElementsByTagName("item").let { items ->
                        (0 until items.length).joinToString(" ") { items.item(it).textContent }
                    }).distinct()
            }
        }
        return out
    }

    private fun ph(text: String) = placeholder.findAll(text).map { it.value }.sorted().toList()

    @Test
    fun everyLocaleHasEveryStringWithSamePlaceholders() {
        val res = resDir()
        val base = File(res, "values").listFiles { f -> f.name.matches(Regex("strings_.*\\.xml")) }!!.sortedBy { it.name }
        val locales = res.listFiles { f -> f.isDirectory && f.name.startsWith("values-") }!!.sortedBy { it.name }
        val problems = mutableListOf<String>()
        var names = 0
        for (file in base) {
            val want = read(file)
            names += want.size
            for (loc in locales) {
                val lf = File(loc, file.name)
                if (!lf.exists()) {
                    problems += "${loc.name}/${file.name} is missing"
                    continue
                }
                val have = read(lf)
                for ((name, phs) in want) {
                    val got = have[name]
                    if (got == null) problems += "${loc.name}/${file.name}: missing $name"
                    else if (got != phs) problems += "${loc.name}/${file.name}: $name has placeholders $got, expected $phs"
                }
            }
        }
        assertTrue("read only ${locales.size} locales, $names names", locales.size >= 3 && names > 400)
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
