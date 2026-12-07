package com.agymobile.runtime

import com.agymobile.contract.AutomationRunStatus
import com.agymobile.contract.AutomationTaskRecord
import com.agymobile.contract.DesktopParityDefaults
import com.agymobile.contract.ExecutionEnvironment
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.SortedSet
import java.util.TreeSet
import java.util.UUID

/**
 * Validated representation of a standard 5-field Unix Cron expression:
 * `minute hour dayOfMonth month dayOfWeek`.
 *
 * Canonical value domains:
 * - [minutes]: `0..59`
 * - [hours]: `0..23`
 * - [daysOfMonth]: `1..31`
 * - [months]: `1..12`
 * - [daysOfWeek]: `0..6` where `0` is Sunday (`7` is normalized to `0` during parsing).
 */
data class ParsedCron(
    val expression: String,
    val minutes: SortedSet<Int>,
    val hours: SortedSet<Int>,
    val daysOfMonth: SortedSet<Int>,
    val months: SortedSet<Int>,
    val daysOfWeek: SortedSet<Int>,
    val isDayOfMonthWildcard: Boolean,
    val isDayOfWeekWildcard: Boolean,
) {
    /**
     * Checks whether [dateTime] satisfies all 5 fields using standard Vixie cron semantics:
     * when both day-of-month and day-of-week are restricted (neither is `*`), matching
     * either field activates the schedule.
     */
    fun matches(dateTime: ZonedDateTime): Boolean {
        if (dateTime.minute !in minutes) return false
        if (dateTime.hour !in hours) return false
        if (dateTime.monthValue !in months) return false
        return matchesDay(dateTime)
    }

    internal fun matchesDay(dateTime: ZonedDateTime): Boolean {
        val domMatches = dateTime.dayOfMonth in daysOfMonth
        val dowMatches = (dateTime.dayOfWeek.value % 7) in daysOfWeek
        return when {
            isDayOfMonthWildcard && isDayOfWeekWildcard -> true
            isDayOfMonthWildcard -> dowMatches
            isDayOfWeekWildcard -> domMatches
            else -> domMatches || dowMatches
        }
    }
}

/**
 * Standard 5-field Unix Cron parser and next-trigger calculator.
 *
 * Supports wildcards (`*`), step intervals (`* / n`), ranges (`a-b`), stepped ranges (`a-b/n`),
 * offset steps (`a/n`), and comma-separated lists (`a,b,c`) across
 * `minute (0-59)`, `hour (0-23)`, `dayOfMonth (1-31)`, `month (1-12)`, and `dayOfWeek (0-7)`.
 * Implemented with pure string/integer parsing (zero regexes) for strict Android ART ICU4C safety.
 */
object CronScheduleParser {

    const val MAX_LOOKAHEAD_DAYS: Long = 366L
    private const val MAX_SEARCH_ITERATIONS: Int = 20_000

    /**
     * Parses and validates a 5-field Unix cron expression.
     */
    fun validate(expr: String): Result<ParsedCron> {
        if (expr.contains('\n') || expr.contains('\r')) {
            return Result.failure(IllegalArgumentException("Cron expression must be a single line."))
        }
        val trimmed = expr.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Cron expression must not be blank."))
        }

        val fields = trimmed.split(' ', '\t').filter { it.isNotEmpty() }
        if (fields.size != 5) {
            return Result.failure(
                IllegalArgumentException(
                    "Cron expression must have exactly 5 fields (minute hour dayOfMonth month dayOfWeek), got ${fields.size}: '$expr'",
                ),
            )
        }

        return runCatching {
            val minutes = parseField(
                raw = fields[0],
                fieldName = "minute",
                min = 0,
                max = 59,
                wildcardMax = 59,
                normalize = { it },
            )
            val hours = parseField(
                raw = fields[1],
                fieldName = "hour",
                min = 0,
                max = 23,
                wildcardMax = 23,
                normalize = { it },
            )
            val daysOfMonth = parseField(
                raw = fields[2],
                fieldName = "dayOfMonth",
                min = 1,
                max = 31,
                wildcardMax = 31,
                normalize = { it },
            )
            val months = parseField(
                raw = fields[3],
                fieldName = "month",
                min = 1,
                max = 12,
                wildcardMax = 12,
                normalize = { it },
            )
            val daysOfWeek = parseField(
                raw = fields[4],
                fieldName = "dayOfWeek",
                min = 0,
                max = 7,
                wildcardMax = 6,
                normalize = { value -> if (value == 7) 0 else value },
            )

            ParsedCron(
                expression = fields.joinToString(" "),
                minutes = minutes,
                hours = hours,
                daysOfMonth = daysOfMonth,
                months = months,
                daysOfWeek = daysOfWeek,
                isDayOfMonthWildcard = fields[2] == "*",
                isDayOfWeekWildcard = fields[4] == "*",
            )
        }
    }

    /**
     * Calculates the next trigger timestamp (epoch milliseconds) strictly after [fromEpochMs]
     * in [zoneId]. Returns `null` if [expr] is invalid or no matching time exists within
     * [MAX_LOOKAHEAD_DAYS] (366 days).
     */
    fun nextTriggerAtMs(
        expr: String,
        fromEpochMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        val parsed = validate(expr).getOrElse { return null }
        val startZdt = Instant.ofEpochMilli(fromEpochMs).atZone(zoneId)
        val limit = startZdt.plusDays(MAX_LOOKAHEAD_DAYS)

        var candidate = startZdt.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1)
        var iterations = 0

        while (!candidate.isAfter(limit) && iterations < MAX_SEARCH_ITERATIONS) {
            iterations++

            // 1. Month
            if (candidate.monthValue !in parsed.months) {
                candidate = candidate.withDayOfMonth(1)
                    .plusMonths(1)
                    .withHour(0)
                    .withMinute(0)
                    .withSecond(0)
                    .withNano(0)
                continue
            }

            // 2. Day (dayOfMonth / dayOfWeek)
            if (!parsed.matchesDay(candidate)) {
                candidate = candidate.plusDays(1)
                    .withHour(0)
                    .withMinute(0)
                    .withSecond(0)
                    .withNano(0)
                continue
            }

            // 3. Hour
            if (candidate.hour !in parsed.hours) {
                val nextHour = parsed.hours.firstOrNull { it > candidate.hour }
                candidate = if (nextHour != null) {
                    candidate.withHour(nextHour)
                        .withMinute(0)
                        .withSecond(0)
                        .withNano(0)
                } else {
                    candidate.plusDays(1)
                        .withHour(0)
                        .withMinute(0)
                        .withSecond(0)
                        .withNano(0)
                }
                continue
            }

            // 4. Minute
            if (candidate.minute !in parsed.minutes) {
                val nextMinute = parsed.minutes.firstOrNull { it > candidate.minute }
                candidate = if (nextMinute != null) {
                    candidate.withMinute(nextMinute)
                        .withSecond(0)
                        .withNano(0)
                } else {
                    candidate.plusHours(1)
                        .withMinute(0)
                        .withSecond(0)
                        .withNano(0)
                }
                continue
            }

            // All fields match
            val epochMs = candidate.toInstant().toEpochMilli()
            if (epochMs <= fromEpochMs) {
                candidate = candidate.plusMinutes(1)
                continue
            }
            if (candidate.isAfter(limit)) {
                return null
            }
            return epochMs
        }

        return null
    }

    private fun parseField(
        raw: String,
        fieldName: String,
        min: Int,
        max: Int,
        wildcardMax: Int,
        normalize: (Int) -> Int,
    ): SortedSet<Int> {
        if (raw.isEmpty()) {
            throw IllegalArgumentException("Empty cron field '$fieldName'.")
        }
        val segments = raw.split(',')
        val values = TreeSet<Int>()

        for (segment in segments) {
            if (segment.isEmpty()) {
                throw IllegalArgumentException("Empty list item in cron field '$fieldName': '$raw'")
            }

            val stepParts = segment.split('/')
            if (stepParts.size > 2) {
                throw IllegalArgumentException("Invalid step syntax in cron field '$fieldName': '$segment'")
            }

            val rangePart = stepParts[0]
            val hasStep = stepParts.size == 2
            val step = if (hasStep) {
                val parsedStep = parseUnsignedInt(stepParts[1])
                    ?: throw IllegalArgumentException("Invalid step value in cron field '$fieldName': '$segment'")
                if (parsedStep <= 0) {
                    throw IllegalArgumentException("Step must be positive in cron field '$fieldName': '$segment'")
                }
                parsedStep
            } else {
                1
            }

            when {
                rangePart == "*" -> {
                    var current = min
                    while (current <= wildcardMax) {
                        values.add(normalize(current))
                        current += step
                    }
                }

                rangePart.contains('-') -> {
                    val bounds = rangePart.split('-')
                    if (bounds.size != 2) {
                        throw IllegalArgumentException("Invalid range in cron field '$fieldName': '$segment'")
                    }
                    val start = parseUnsignedInt(bounds[0])
                        ?: throw IllegalArgumentException("Invalid range start in cron field '$fieldName': '$segment'")
                    val end = parseUnsignedInt(bounds[1])
                        ?: throw IllegalArgumentException("Invalid range end in cron field '$fieldName': '$segment'")
                    if (start !in min..max || end !in min..max) {
                        throw IllegalArgumentException(
                            "Range $start-$end out of bounds ($min..$max) for cron field '$fieldName'.",
                        )
                    }
                    if (start > end) {
                        throw IllegalArgumentException(
                            "Inverted range $start-$end in cron field '$fieldName'.",
                        )
                    }
                    var current = start
                    while (current <= end) {
                        values.add(normalize(current))
                        current += step
                    }
                }

                else -> {
                    val single = parseUnsignedInt(rangePart)
                        ?: throw IllegalArgumentException("Invalid token in cron field '$fieldName': '$segment'")
                    if (single !in min..max) {
                        throw IllegalArgumentException(
                            "Value $single out of bounds ($min..$max) for cron field '$fieldName'.",
                        )
                    }
                    if (hasStep) {
                        val effectiveEnd = if (single <= wildcardMax) wildcardMax else max
                        var current = single
                        while (current <= effectiveEnd) {
                            values.add(normalize(current))
                            current += step
                        }
                    } else {
                        values.add(normalize(single))
                    }
                }
            }
        }

        if (values.isEmpty()) {
            throw IllegalArgumentException("Cron field '$fieldName' resolved to no valid values: '$raw'")
        }
        return values
    }

    private fun parseUnsignedInt(token: String): Int? {
        if (token.isEmpty() || !token.all { it in '0'..'9' }) return null
        return token.toIntOrNull()
    }
}

/**
 * Serializer/deserializer bridging [AutomationTaskRecord] lists and desktop-compatible
 * `sidecar.json` schedule manifests (`"type": "builtin: schedule"`, `"schedules": [...]`).
 */
object SidecarScheduleCodec {

    const val SIDECAR_SCHEMA_VERSION: Int = 1
    const val SIDECAR_SCHEDULE_TYPE: String = "builtin: schedule"

    private val prettyJson = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val parserJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Encodes [tasks] into desktop-compatible `sidecar.json` containing
     * `"type": "builtin: schedule"` and `"schedules": [...]`.
     */
    fun encode(tasks: List<AutomationTaskRecord>): String {
        val root = buildJsonObject {
            put("version", SIDECAR_SCHEMA_VERSION)
            put("type", SIDECAR_SCHEDULE_TYPE)
            put(
                "schedules",
                buildJsonArray {
                    tasks.forEach { task ->
                        add(
                            buildJsonObject {
                                put("id", task.id)
                                put("name", task.name)
                                put("cron", task.cronExpression)
                                put("prompt", task.prompt)
                                put("projectId", task.projectId.ifBlank { DesktopParityDefaults.DEFAULT_PROJECT_ID })
                                put("environment", ExecutionEnvironment.fromStoredValue(task.environment).name)
                                put("enabled", task.enabled)
                            },
                        )
                    }
                },
            )
        }
        return prettyJson.encodeToString(JsonObject.serializer(), root)
    }

    /**
     * Decodes a desktop `sidecar.json` schedule manifest into validated [AutomationTaskRecord] entries.
     * Supports both `cron` (or `cronExpression`) and fallback `intervalSeconds` per §5.1.
     */
    fun decode(
        json: String,
        clock: () -> Long = System::currentTimeMillis,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Result<List<AutomationTaskRecord>> = runCatching {
        val raw = json.trim()
        if (raw.isEmpty()) {
            throw IllegalArgumentException("Sidecar JSON must not be blank.")
        }

        val root = parserJson.parseToJsonElement(raw) as? JsonObject
            ?: throw IllegalArgumentException("Sidecar JSON root must be a JSON object.")

        val rawType = root.stringOrNull("type")?.trim().orEmpty()
        val normalizedType = normalizeSidecarType(rawType)
        if (normalizedType != "builtin:schedule") {
            throw IllegalArgumentException(
                "Unsupported sidecar type '$rawType'; expected '$SIDECAR_SCHEDULE_TYPE'.",
            )
        }

        val schedules = root["schedules"] as? JsonArray
            ?: throw IllegalArgumentException("Sidecar JSON must contain a 'schedules' array.")

        val now = clock()
        val byId = LinkedHashMap<String, AutomationTaskRecord>(schedules.size)

        schedules.forEachIndexed { index, element ->
            val obj = element as? JsonObject
                ?: throw IllegalArgumentException("Schedule entry #$index must be a JSON object.")

            val id = obj.stringOrNull("id")?.trim()?.takeIf { it.isNotEmpty() }
                ?: "auto-${UUID.randomUUID()}"
            val name = obj.stringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalArgumentException("Schedule entry #$index is missing a non-blank 'name'.")
            val prompt = obj.stringOrNull("prompt")?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalArgumentException("Schedule entry '$name' is missing a non-blank 'prompt'.")

            val rawCron = obj.stringOrNull("cron")?.trim()?.takeIf { it.isNotEmpty() }
                ?: obj.stringOrNull("cronExpression")?.trim()?.takeIf { it.isNotEmpty() }
            val intervalSeconds = obj.longOrNull("intervalSeconds")

            val resolvedCron = when {
                rawCron != null -> {
                    CronScheduleParser.validate(rawCron).getOrElse { error ->
                        throw IllegalArgumentException(
                            "Schedule '$name' has invalid cron expression '$rawCron': ${error.message}",
                            error,
                        )
                    }.expression
                }

                intervalSeconds != null && intervalSeconds > 0L -> {
                    intervalSecondsToCron(intervalSeconds)
                }

                else -> {
                    throw IllegalArgumentException(
                        "Schedule '$name' must define a valid 'cron' expression or positive 'intervalSeconds'.",
                    )
                }
            }

            val projectId = obj.stringOrNull("projectId")?.trim()?.takeIf { it.isNotEmpty() }
                ?: DesktopParityDefaults.DEFAULT_PROJECT_ID
            val environment = ExecutionEnvironment.fromStoredValue(obj.stringOrNull("environment")).name
            val enabled = obj.booleanOrNull("enabled") ?: true
            val nextRunAtMs = if (enabled) {
                CronScheduleParser.nextTriggerAtMs(resolvedCron, now, zoneId)
            } else {
                null
            }

            byId[id] = AutomationTaskRecord(
                id = id,
                name = name,
                cronExpression = resolvedCron,
                prompt = prompt,
                projectId = projectId,
                environment = environment,
                enabled = enabled,
                createdAtMs = now,
                lastRunAtMs = null,
                lastRunStatus = AutomationRunStatus.IDLE,
                lastRunSummary = "",
                nextRunAtMs = nextRunAtMs,
            )
        }

        byId.values.toList()
    }

    private fun normalizeSidecarType(rawType: String): String =
        rawType.lowercase(Locale.ROOT).filterNot { it.isWhitespace() }

    private fun intervalSecondsToCron(intervalSeconds: Long): String {
        val minutes = ((intervalSeconds + 59L) / 60L).coerceAtLeast(1L)
        return when {
            minutes == 1L -> "* * * * *"
            minutes < 60L -> "*/$minutes * * * *"
            minutes % 60L == 0L && minutes < 1440L -> "0 */${minutes / 60L} * * *"
            else -> "0 0 * * *"
        }
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.booleanOrNull(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.longOrNull(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull
}
