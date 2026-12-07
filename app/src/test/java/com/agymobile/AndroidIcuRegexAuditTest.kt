package com.agymobile

import com.agymobile.engine.SecurityLogSanitizer
import com.agymobile.engine.StreamJsonSessionEngine
import com.agymobile.mcp.ssh.SshHostKeyVerifier
import com.agymobile.mcp.ssh.SshLogRedactor
import com.agymobile.mcp.ssh.SshPathGuard
import com.agymobile.runtime.OAuthOutputParser
import com.agymobile.runtime.TarGzPluginExtractor
import com.agymobile.runtime.WorkspaceTrashManager
import com.agymobile.ui.components.MarkdownParser
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * Static regression audit ensuring all regular expressions shipped in `app/src/main/java` are
 * compatible with Android ART's ICU4C regex engine (`com.android.icu.util.regex.PatternNative`).
 *
 * Desktop JVM `java.util.regex.Pattern` silently accepts standalone unescaped `{`, `}`, or `]`
 * outside quantifiers/character classes, whereas Android ART's ICU4C engine throws
 * `PatternSyntaxException` at `<clinit>` / compile time and crashes app cold start.
 */
class AndroidIcuRegexAuditTest {

    @Test
    fun `auditor rejects known Android ICU4C crash patterns and accepts fixed pattern`() {
        val buggyForkBomb = """:\(\)\s*\{[^}]*:\s*\|\s*:[^}]*}\s*;\s*:"""
        val violations = findAndroidIcuViolations(buggyForkBomb)
        assertTrue(
            "Expected ICU4C auditor to flag unescaped '}' in buggy fork bomb regex",
            violations.any { it.contains("unescaped '}'") },
        )

        val fixedForkBomb = """:\(\)\s*\{[^\}]*:\s*\|\s*:[^\}]*\}\s*;\s*:"""
        val fixedViolations = findAndroidIcuViolations(fixedForkBomb)
        assertTrue(
            "Expected fixed fork bomb regex to pass ICU4C audit, got: $fixedViolations",
            fixedViolations.isEmpty(),
        )

        assertTrue(findAndroidIcuViolations("""foo{bar}""").isNotEmpty())
        assertTrue(findAndroidIcuViolations("""foo]bar""").isNotEmpty())
        assertTrue(findAndroidIcuViolations("""(?d)foo""").isNotEmpty())
        assertTrue(findAndroidIcuViolations("""(?U)foo""").isNotEmpty())
        assertTrue(findAndroidIcuViolations("""[a[b]]""").isNotEmpty())
        assertTrue(findAndroidIcuViolations("""[a-z&&[^b]]""").isNotEmpty())
    }

    @Test
    fun `all compiled Regex fields in core classes pass Android ICU4C compatibility audit`() {
        // Explicitly initialize SshPathGuard first (reproduces the vivo Android 13 cold-start path).
        SshPathGuard()

        val targetClasses = listOf(
            SshPathGuard::class.java,
            SecurityLogSanitizer::class.java,
            SshLogRedactor::class.java,
            SshHostKeyVerifier::class.java,
            OAuthOutputParser::class.java,
            TarGzPluginExtractor::class.java,
            MarkdownParser::class.java,
            StreamJsonSessionEngine::class.java,
            WorkspaceTrashManager::class.java,
        )

        var auditedCount = 0
        val failures = mutableListOf<String>()

        for (clazz in targetClasses) {
            val owners = buildList<Pair<Class<*>, Any?>> {
                add(clazz to runCatching { clazz.getDeclaredField("INSTANCE").get(null) }.getOrNull())
                val companion = runCatching { clazz.getDeclaredField("Companion").get(null) }.getOrNull()
                if (companion != null) {
                    add(companion.javaClass to companion)
                }
            }

            for ((ownerClass, instance) in owners) {
                for (field in ownerClass.declaredFields) {
                    if (field.type != Regex::class.java) continue
                    field.isAccessible = true
                    val regex = when {
                        Modifier.isStatic(field.modifiers) -> field.get(null) as? Regex
                        instance != null -> field.get(instance) as? Regex
                        else -> null
                    } ?: continue

                    auditedCount++
                    val violations = findAndroidIcuViolations(regex.pattern)
                    for (v in violations) {
                        failures += "${clazz.simpleName}.${field.name}: $v (pattern=${regex.pattern})"
                    }
                }
            }
        }

        assertTrue("Expected to audit at least 20 compiled Regex fields, audited $auditedCount", auditedCount >= 20)
        assertTrue("Android ICU4C regex violations found:\n${failures.joinToString("\n")}", failures.isEmpty())
    }

    @Test
    fun `all Regex literals across app src main java pass Android ICU4C compatibility audit`() {
        val mainSrcDir = locateMainJavaDir()
        assertTrue("Could not locate app/src/main/java directory", mainSrcDir.isDirectory)

        val ktFiles = mainSrcDir.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .toList()
        assertFalse("Expected Kotlin source files under ${mainSrcDir.path}", ktFiles.isEmpty())

        var auditedCount = 0
        val failures = mutableListOf<String>()

        for (file in ktFiles) {
            val content = file.readText(Charsets.UTF_8)
            val relativePath = file.relativeTo(mainSrcDir).path.replace('\\', '/')
            val extracted = extractRegexLiterals(content)
            for ((lineNumber, pattern) in extracted) {
                auditedCount++
                // Verify JVM compilation succeeds too
                Regex(pattern)
                val violations = findAndroidIcuViolations(pattern)
                for (v in violations) {
                    failures += "$relativePath:$lineNumber: $v (pattern=$pattern)"
                }
            }
        }

        assertTrue("Expected to audit at least 30 source Regex literals, audited $auditedCount", auditedCount >= 30)
        assertTrue("Android ICU4C source regex violations found:\n${failures.joinToString("\n")}", failures.isEmpty())
    }

    private fun locateMainJavaDir(): File {
        val candidates = listOf(
            File("src/main/java"),
            File("app/src/main/java"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Unable to find src/main/java from working dir ${File("").absolutePath}")
    }

    /**
     * Extracts literal regex patterns from `Regex("...")`, `Regex("""...""")`,
     * `Pattern.compile("...")`, `"..." .toRegex()`, and `"""...""".toRegex()`.
     */
    private fun extractRegexLiterals(source: String): List<Pair<Int, String>> {
        val results = mutableListOf<Pair<Int, String>>()

        // 1. Regex("""...""") or Pattern.compile("""...""")
        val tripleQuote = "\"\"\""
        val rawCallRegex = Regex("(?:Regex|Pattern\\.compile)\\s*\\(\\s*$tripleQuote([\\s\\S]*?)$tripleQuote")
        for (match in rawCallRegex.findAll(source)) {
            val line = source.substring(0, match.range.first).count { it == '\n' } + 1
            val raw = decodeKotlinRawStringTemplate(match.groupValues[1])
            results += line to raw
        }

        // 2. Regex("...") or Pattern.compile("...") (skip triple-quoted matches)
        val stdCallRegex = Regex("(?:Regex|Pattern\\.compile)\\s*\\(\\s*\"((?:[^\"\\\\\\n]|\\\\.)*)\"(?!\")")
        for (match in stdCallRegex.findAll(source)) {
            // Avoid matching empty "" at start of """
            val afterQuoteIdx = match.range.last
            if (afterQuoteIdx + 1 < source.length && source[afterQuoteIdx + 1] == '"') continue
            val line = source.substring(0, match.range.first).count { it == '\n' } + 1
            val decoded = decodeKotlinStandardString(match.groupValues[1])
            results += line to decoded
        }

        // 3. """...""".toRegex(...)
        val rawToRegex = Regex("$tripleQuote([\\s\\S]*?)$tripleQuote\\s*\\.toRegex\\s*\\(")
        for (match in rawToRegex.findAll(source)) {
            val line = source.substring(0, match.range.first).count { it == '\n' } + 1
            val raw = decodeKotlinRawStringTemplate(match.groupValues[1])
            results += line to raw
        }

        // 4. "...".toRegex(...)
        val stdToRegex = Regex("(?<!\")\"((?:[^\"\\\\\\n]|\\\\.)*)\"\\s*\\.toRegex\\s*\\(")
        for (match in stdToRegex.findAll(source)) {
            val line = source.substring(0, match.range.first).count { it == '\n' } + 1
            val decoded = decodeKotlinStandardString(match.groupValues[1])
            results += line to decoded
        }

        return results
    }

    private fun decodeKotlinRawStringTemplate(raw: String): String =
        raw.replace("\${'$'}", "$")

    private fun decodeKotlinStandardString(escaped: String): String {
        val sb = StringBuilder(escaped.length)
        var i = 0
        while (i < escaped.length) {
            val c = escaped[i]
            if (c == '\\' && i + 1 < escaped.length) {
                when (val next = escaped[i + 1]) {
                    '\\' -> { sb.append('\\'); i += 2 }
                    '"' -> { sb.append('"'); i += 2 }
                    '\'' -> { sb.append('\''); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    '$' -> { sb.append('$'); i += 2 }
                    'u' -> {
                        if (i + 5 < escaped.length) {
                            val code = escaped.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 6
                                continue
                            }
                        }
                        sb.append(c)
                        i++
                    }
                    else -> { sb.append(c); i++ }
                }
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    /**
     * Checks [pattern] for constructs that pass Desktop JVM `java.util.regex.Pattern` but fail or
     * behave incompatibly on Android ART's ICU4C regex engine (`PatternNative.compileImpl`).
     */
    private fun findAndroidIcuViolations(pattern: String): List<String> {
        val violations = mutableListOf<String>()
        var i = 0
        var inCharClass = false
        var charClassStart = -1
        var inQuote = false // inside \Q ... \E

        while (i < pattern.length) {
            val c = pattern[i]

            if (inQuote) {
                if (c == '\\' && i + 1 < pattern.length && pattern[i + 1] == 'E') {
                    inQuote = false
                    i += 2
                } else {
                    i++
                }
                continue
            }

            if (c == '\\') {
                if (i + 1 >= pattern.length) {
                    violations += "trailing backslash at index $i"
                    break
                }
                val next = pattern[i + 1]
                when (next) {
                    'Q' -> {
                        inQuote = true
                        i += 2
                    }
                    'p', 'P', 'N', 'x' -> {
                        // Unicode property \p{...} / \P{...} / \N{...} or hex \x{...}
                        if (i + 2 < pattern.length && pattern[i + 2] == '{') {
                            val closeIdx = pattern.indexOf('}', i + 3)
                            if (closeIdx < 0) {
                                violations += "unclosed '\\$next{' at index $i"
                                i += 3
                            } else {
                                i = closeIdx + 1
                            }
                        } else {
                            i += 2
                        }
                    }
                    else -> i += 2
                }
                continue
            }

            if (inCharClass) {
                // First char after '[' (or '[^') may be ']' literally
                val isFirstCharInClass = (i == charClassStart + 1) ||
                    (i == charClassStart + 2 && pattern[charClassStart + 1] == '^')
                when {
                    c == ']' && !isFirstCharInClass -> {
                        inCharClass = false
                        i++
                    }
                    c == '[' -> {
                        violations += "unescaped '[' inside character class at index $i"
                        i++
                    }
                    c == '&' && i + 1 < pattern.length && pattern[i + 1] == '&' -> {
                        violations += "unescaped '&&' inside character class at index $i (ICU4C set intersection)"
                        i += 2
                    }
                    c == '-' && i + 1 < pattern.length && pattern[i + 1] == '-' -> {
                        violations += "unescaped '--' inside character class at index $i (ICU4C set difference)"
                        i += 2
                    }
                    else -> i++
                }
                continue
            }

            when (c) {
                '[' -> {
                    inCharClass = true
                    charClassStart = i
                    i++
                }
                ']' -> {
                    violations += "standalone unescaped ']' outside character class at index $i"
                    i++
                }
                '{' -> {
                    val quantifierEnd = matchValidQuantifierEnd(pattern, i)
                    if (quantifierEnd == null) {
                        violations += "unescaped '{' outside quantifier context at index $i"
                        i++
                    } else {
                        i = quantifierEnd + 1
                    }
                }
                '}' -> {
                    violations += "unescaped '}' outside quantifier context at index $i"
                    i++
                }
                '(' -> {
                    if (i + 1 < pattern.length && pattern[i + 1] == '?') {
                        val flagCheckEnd = checkInlineFlags(pattern, i + 2, violations)
                        i = flagCheckEnd
                    } else {
                        i++
                    }
                }
                else -> i++
            }
        }

        if (inCharClass) {
            violations += "unclosed character class starting at index $charClassStart"
        }

        return violations
    }

    /**
     * If [pattern] at [openBraceIndex] is a valid ICU4C quantifier (`{n}`, `{n,}`, `{n,m}`),
     * returns the index of the matching `}`. Otherwise returns `null`.
     */
    private fun matchValidQuantifierEnd(pattern: String, openBraceIndex: Int): Int? {
        var j = openBraceIndex + 1
        val startDigits = j
        while (j < pattern.length && pattern[j].isDigit()) j++
        if (j == startDigits) return null
        if (j < pattern.length && pattern[j] == '}') return j
        if (j < pattern.length && pattern[j] == ',') {
            j++
            while (j < pattern.length && pattern[j].isDigit()) j++
            if (j < pattern.length && pattern[j] == '}') return j
        }
        return null
    }

    private fun checkInlineFlags(pattern: String, startIndex: Int, violations: MutableList<String>): Int {
        var j = startIndex
        while (j < pattern.length) {
            val ch = pattern[j]
            when (ch) {
                'i', 'm', 's', 'u', 'x', 'w', '-' -> j++
                'd', 'U' -> {
                    violations += "unsupported JVM-only inline flag '(?...$ch)' at index $j"
                    j++
                }
                ':', ')' -> return j + 1
                else -> return startIndex
            }
        }
        return startIndex
    }
}
