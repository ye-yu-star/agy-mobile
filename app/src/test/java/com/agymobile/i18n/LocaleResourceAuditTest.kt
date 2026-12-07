package com.agymobile.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Static audit ensuring the four shipped string resources stay perfectly in sync:
 *
 * 1. Every `<string name="...">` key in `values/strings.xml` (English default) exists in
 *    `values-zh-rCN`, `values-zh-rTW`, and `values-ja`, and vice versa — no missing or extra keys.
 * 2. Every `%1$s` / `%1$d` style positional format placeholder matches exactly across all four
 *    locales, preventing runtime `IllegalFormatException` / `MissingFormatArgumentException`
 *    crashes when the same code path formats a string in a different language.
 *
 * The parsing here is deliberately simple (line-based, anchored on the `name="..."` attribute)
 * rather than pulling in an XML parser, so it runs on the plain JVM unit-test classpath and stays
 * free of Android resource tooling.
 */
class LocaleResourceAuditTest {

    private val locales = listOf(
        "values" to "en",
        "values-zh-rCN" to "zh-rCN",
        "values-zh-rTW" to "zh-rTW",
        "values-ja" to "ja",
    )

    private val expectedLocaleDirs = listOf(
        "values",
        "values-zh-rCN",
        "values-zh-rTW",
        "values-ja",
    )

    @Test
    fun `all four locale directories exist and each defines strings xml`() {
        for (dir in expectedLocaleDirs) {
            val file = stringsFile(dir)
            assertTrue("Missing $dir/strings.xml", file.isFile)
        }
    }

    @Test
    fun `string keys are 100 percent identical across all four locales`() {
        val reference = parseKeys(stringsFile("values"))
        assertTrue("values/strings.xml must define app_name", reference.contains("app_name"))

        for (dir in listOf("values-zh-rCN", "values-zh-rTW", "values-ja")) {
            val keys = parseKeys(stringsFile(dir))
            val missing = reference - keys
            val extra = keys - reference
            assertEquals(
                "$dir: missing keys: ${missing.sorted()}",
                emptySet<String>(),
                missing,
            )
            assertEquals(
                "$dir: extra keys: ${extra.sorted()}",
                emptySet<String>(),
                extra,
            )
        }
    }

    @Test
    fun `format placeholders match exactly across all four locales`() {
        val reference = parseValues(stringsFile("values"))
        for (dir in listOf("values-zh-rCN", "values-zh-rTW", "values-ja")) {
            val values = parseValues(stringsFile(dir))
            val keys = reference.keys
            for (key in keys) {
                val expectedPlaceholders = extractPlaceholders(reference.getValue(key))
                val actualPlaceholders = extractPlaceholders(values.getValue(key))
                assertEquals(
                    "$dir/$key placeholder mismatch (default=${reference.getValue(key)}, actual=${values.getValue(key)})",
                    expectedPlaceholders,
                    actualPlaceholders,
                )
            }
        }
    }

    @Test
    fun `no string value is empty or left untranslated as placeholder token`() {
        for ((dir, _) in locales) {
            val values = parseValues(stringsFile(dir))
            for ((key, value) in values) {
                assertTrue("$dir/$key must not be empty", value.isNotBlank())
                assertTrue(
                    "$dir/$key looks like an unedited template placeholder",
                    !value.trimStart().startsWith("TODO"),
                )
            }
        }
    }

    @Test
    fun `all formatted strings across all four locales succeed with String format`() {
        for ((dir, _) in locales) {
            val values = parseValues(stringsFile(dir))
            var checkedCount = 0
            for ((key, value) in values) {
                val placeholders = extractPlaceholders(value)
                if (placeholders.isEmpty()) continue
                checkedCount++
                val args = buildMockArgs(placeholders)
                try {
                    val formatted = String.format(Locale.US, value, *args)
                    assertTrue("$dir/$key formatted result must not be blank", formatted.isNotBlank())
                } catch (e: Exception) {
                    fail("$dir/$key failed String.format(value=\"$value\"): ${e.javaClass.simpleName}: ${e.message}")
                }
            }
            assertTrue("$dir must have at least one formatted string", checkedCount > 0)
        }
    }

    private fun buildMockArgs(placeholders: List<String>): Array<Any> {
        var maxPositional = 0
        var sequentialCount = 0
        val argByIndex = mutableMapOf<Int, Any>()
        for (ph in placeholders) {
            val conversion = ph.last()
            val mockVal: Any = when (conversion) {
                'd', 'x', 'X', 'o' -> 42
                'f', 'e', 'E', 'g', 'G' -> 1.5
                'b', 'B' -> true
                'c', 'C' -> 'A'
                else -> "sample"
            }
            val dollarIdx = ph.indexOf('$')
            if (dollarIdx > 1) {
                val pos = ph.substring(1, dollarIdx).toInt()
                if (pos > maxPositional) maxPositional = pos
                argByIndex[pos] = mockVal
            } else {
                sequentialCount++
                argByIndex[sequentialCount] = mockVal
            }
        }
        val size = maxOf(maxPositional, sequentialCount)
        return Array(size) { idx -> argByIndex[idx + 1] ?: "sample" }
    }

    private fun stringsFile(dir: String): File {
        val candidates = listOf(
            File("src/main/res/$dir/strings.xml"),
            File("app/src/main/res/$dir/strings.xml"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Unable to find $dir/strings.xml from working dir ${File("").absolutePath}")
    }

    /**
     * Extracts the set of `name` attributes from `<string name="...">` elements.
     */
    private fun parseKeys(file: File): Set<String> {
        val keys = LinkedHashSet<String>()
        for (line in file.readLines()) {
            val name = extractName(line)
            if (name != null) keys += name
        }
        return keys
    }

    /**
     * Extracts a `name -> value` map. Values are decoded for `\'`, `\"`, `&amp;`, `&lt;`, `&gt;`
     * and the `<string>` open/close tags are stripped so placeholder extraction sees real text.
     */
    private fun parseValues(file: File): Map<String, String> {
        val values = LinkedHashMap<String, String>()
        for (line in file.readLines()) {
            val name = extractName(line)
            if (name == null) continue
            val raw = line.substringAfter(">").substringBeforeLast("<").trim()
            val decoded = raw
                .replace("\\'", "'")
                .replace("\\\"", "\"")
                .replace("\\@", "@")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
            values[name] = decoded
        }
        return values
    }

    private fun extractName(line: String): String? {
        val marker = "<string "
        if (!line.contains(marker)) return null
        val nameStart = line.indexOf("name=\"")
        if (nameStart < 0) return null
        val valueStart = nameStart + "name=\"".length
        val valueEnd = line.indexOf('"', valueStart)
        if (valueEnd < 0) return null
        return line.substring(valueStart, valueEnd)
    }

    /**
     * Collects positional format specifiers of the form `%1$s`, `%2$d`, `%3$f`, etc. The order in
     * which they appear in the returned list is significant: a translation that reorders
     * placeholders would otherwise pass a set comparison but still format incorrectly.
     */
    private fun extractPlaceholders(value: String): List<String> {
        val placeholders = mutableListOf<String>()
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '%' && i + 1 < value.length) {
                // Handle %% (literal percent, not a placeholder)
                if (value[i + 1] == '%') {
                    i += 2
                    continue
                }
                // Match %N$<conversion> where N is 1..2 digits and conversion is s/d/f/x etc.
                val next = value[i + 1]
                if (next.isDigit()) {
                    val j = i + 1
                    var k = j
                    while (k < value.length && value[k].isDigit()) k++
                    if (k < value.length && value[k] == '$' && k + 1 < value.length) {
                        val conversion = value[k + 1]
                        placeholders += value.substring(i, k + 2)
                        i = k + 2
                        continue
                    }
                }
                // %s / %d without positional index
                if (next in "sdfxXbBcCeEgGhn") {
                    placeholders += value.substring(i, i + 2)
                    i += 2
                    continue
                }
            }
            i++
        }
        return placeholders
    }
}
