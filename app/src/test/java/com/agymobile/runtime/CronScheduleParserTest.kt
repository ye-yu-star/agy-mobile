package com.agymobile.runtime

import com.agymobile.contract.AutomationTaskRecord
import com.agymobile.contract.DesktopParityDefaults
import com.agymobile.contract.ExecutionEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class CronScheduleParserTest {

    @Test
    fun `validate parses wildcards steps ranges stepped ranges lists and sunday 7`() {
        val everyMinute = CronScheduleParser.validate("* * * * *").getOrThrow()
        assertEquals(60, everyMinute.minutes.size)
        assertEquals(24, everyMinute.hours.size)
        assertEquals(31, everyMinute.daysOfMonth.size)
        assertEquals(12, everyMinute.months.size)
        assertEquals((0..6).toSet(), everyMinute.daysOfWeek)

        val stepped = CronScheduleParser.validate("*/15 8-18/2 1,15 1-6/2 5-7").getOrThrow()
        assertEquals(setOf(0, 15, 30, 45), stepped.minutes)
        assertEquals(setOf(8, 10, 12, 14, 16, 18), stepped.hours)
        assertEquals(setOf(1, 15), stepped.daysOfMonth)
        assertEquals(setOf(1, 3, 5), stepped.months)
        // 5=Fri, 6=Sat, 7->0=Sun
        assertEquals(setOf(0, 5, 6), stepped.daysOfWeek)

        val combinedList = CronScheduleParser.validate("0,10-20/5,45 9 * * 1-5").getOrThrow()
        assertEquals(setOf(0, 10, 15, 20, 45), combinedList.minutes)
        assertEquals(setOf(9), combinedList.hours)
        assertEquals(setOf(1, 2, 3, 4, 5), combinedList.daysOfWeek)
    }

    @Test
    fun `validate rejects malformed and out-of-range expressions`() {
        val invalidExpressions = listOf(
            "",
            "   ",
            "* * * *",
            "* * * * * *",
            "60 * * * *",
            "* 24 * * *",
            "* * 0 * *",
            "* * 32 * *",
            "* * * 0 *",
            "* * * 13 *",
            "* * * * 8",
            "*/0 * * * *",
            "*/-5 * * * *",
            "*/2/3 * * * *",
            "10-5 * * * *",
            "1-2-3 * * * *",
            "1,,2 * * * *",
            ",1 * * * *",
            "1, * * * *",
            "abc * * * *",
            "* * ? * *",
            "0 9 * * *\n0 10 * * *",
        )

        for (expr in invalidExpressions) {
            val result = CronScheduleParser.validate(expr)
            assertTrue("Expected cron '$expr' to fail validation", result.isFailure)
            assertNull(
                "Expected nextTriggerAtMs to return null for invalid cron '$expr'",
                CronScheduleParser.nextTriggerAtMs(expr, 1_700_000_000_000L, ZoneId.of("UTC")),
            )
        }
    }

    @Test
    fun `nextTriggerAtMs computes exact next timestamps across minute hour weekday and year boundaries`() {
        val utc = ZoneId.of("UTC")

        // Exact minute boundary must advance strictly forward to the next minute
        val exactMinute = ZonedDateTime.of(2026, 6, 15, 10, 30, 0, 0, utc)
        val nextEveryMin = CronScheduleParser.nextTriggerAtMs("* * * * *", exactMinute.toInstant().toEpochMilli(), utc)
        assertEquals(
            ZonedDateTime.of(2026, 6, 15, 10, 31, 0, 0, utc).toInstant().toEpochMilli(),
            nextEveryMin,
        )

        // Friday 2026-06-19 10:00 -> next weekday 09:00 is Monday 2026-06-22 09:00
        val fridayMorning = ZonedDateTime.of(2026, 6, 19, 10, 0, 0, 0, utc)
        val nextWeekday = CronScheduleParser.nextTriggerAtMs("0 9 * * 1-5", fridayMorning.toInstant().toEpochMilli(), utc)
        assertEquals(
            ZonedDateTime.of(2026, 6, 22, 9, 0, 0, 0, utc).toInstant().toEpochMilli(),
            nextWeekday,
        )

        // Year rollover: 2026-12-31 23:45 -> 2027-01-01 00:00
        val newYearsEve = ZonedDateTime.of(2026, 12, 31, 23, 45, 0, 0, utc)
        val nextYear = CronScheduleParser.nextTriggerAtMs("0 0 1 1 *", newYearsEve.toInstant().toEpochMilli(), utc)
        assertEquals(
            ZonedDateTime.of(2027, 1, 1, 0, 0, 0, 0, utc).toInstant().toEpochMilli(),
            nextYear,
        )

        // Timezone awareness (Asia/Shanghai UTC+8)
        val shanghai = ZoneId.of("Asia/Shanghai")
        val shanghaiTime = ZonedDateTime.of(2026, 6, 15, 8, 50, 0, 0, shanghai)
        val nextShanghai = CronScheduleParser.nextTriggerAtMs("0 9 * * *", shanghaiTime.toInstant().toEpochMilli(), shanghai)
        assertEquals(
            ZonedDateTime.of(2026, 6, 15, 9, 0, 0, 0, shanghai).toInstant().toEpochMilli(),
            nextShanghai,
        )
    }

    @Test
    fun `nextTriggerAtMs enforces 366-day anti-infinite-loop cap for impossible dates`() {
        val utc = ZoneId.of("UTC")
        val from = ZonedDateTime.of(2026, 1, 1, 0, 0, 0, 0, utc).toInstant().toEpochMilli()

        // Feb 31 never exists; must terminate cleanly and return null
        val impossible = CronScheduleParser.nextTriggerAtMs("0 0 31 2 *", from, utc)
        assertNull(impossible)

        // Feb 29 does not occur within 366 days of 2026-01-01 (next leap year is 2028)
        val nonLeap = CronScheduleParser.nextTriggerAtMs("0 0 29 2 *", from, utc)
        assertNull(nonLeap)
    }

    @Test
    fun `sidecar schedule codec round-trips tasks and supports intervalSeconds`() {
        val utc = ZoneId.of("UTC")
        val baseTime = ZonedDateTime.of(2026, 6, 15, 8, 0, 0, 0, utc).toInstant().toEpochMilli()

        val tasks = listOf(
            AutomationTaskRecord(
                id = "auto-morning",
                name = "Morning Digest",
                cronExpression = "0 9 * * 1-5",
                prompt = "Summarize repository activity",
                projectId = DesktopParityDefaults.DEFAULT_PROJECT_ID,
                environment = ExecutionEnvironment.LOCAL_SANDBOX.name,
                enabled = true,
            ),
            AutomationTaskRecord(
                id = "auto-cloud",
                name = "Cloud Health Check",
                cronExpression = "*/30 * * * *",
                prompt = "Check remote agent status",
                projectId = DesktopParityDefaults.CLOUD_REMOTE_PROJECT_ID,
                environment = ExecutionEnvironment.CLOUD_REMOTE_AGENT.name,
                enabled = false,
            ),
        )

        val exported = SidecarScheduleCodec.encode(tasks)
        assertTrue(exported.contains("\"type\": \"builtin: schedule\""))
        assertTrue(exported.contains("\"schedules\""))

        val decoded = SidecarScheduleCodec.decode(exported, clock = { baseTime }, zoneId = utc).getOrThrow()
        assertEquals(2, decoded.size)

        assertEquals("auto-morning", decoded[0].id)
        assertEquals("Morning Digest", decoded[0].name)
        assertEquals("0 9 * * 1-5", decoded[0].cronExpression)
        assertEquals("Summarize repository activity", decoded[0].prompt)
        assertEquals(DesktopParityDefaults.DEFAULT_PROJECT_ID, decoded[0].projectId)
        assertEquals(ExecutionEnvironment.LOCAL_SANDBOX.name, decoded[0].environment)
        assertTrue(decoded[0].enabled)
        assertNotNull(decoded[0].nextRunAtMs)

        assertEquals("auto-cloud", decoded[1].id)
        assertEquals("*/30 * * * *", decoded[1].cronExpression)
        assertEquals(ExecutionEnvironment.CLOUD_REMOTE_AGENT.name, decoded[1].environment)
        assertEquals(false, decoded[1].enabled)
        assertNull(decoded[1].nextRunAtMs)

        // intervalSeconds fallback compatibility per §5.1
        val intervalManifest = """
            {
              "type": "builtin: schedule",
              "schedules": [
                {
                  "id": "auto-interval",
                  "name": "Every 10 Minutes",
                  "intervalSeconds": 600,
                  "prompt": "Ping service"
                }
              ]
            }
        """.trimIndent()
        val intervalDecoded = SidecarScheduleCodec.decode(intervalManifest, clock = { baseTime }, zoneId = utc).getOrThrow()
        assertEquals(1, intervalDecoded.size)
        assertEquals("*/10 * * * *", intervalDecoded.single().cronExpression)
        assertEquals(DesktopParityDefaults.DEFAULT_PROJECT_ID, intervalDecoded.single().projectId)
    }

    @Test
    fun `sidecar schedule codec rejects invalid type malformed json and bad cron`() {
        assertTrue(SidecarScheduleCodec.decode("not-json").isFailure)
        assertTrue(
            SidecarScheduleCodec.decode("""{"type": "builtin: webui", "schedules": []}""").isFailure,
        )
        assertTrue(
            SidecarScheduleCodec.decode(
                """{"type": "builtin: schedule", "schedules": [{"name": "Bad", "cron": "99 * * * *", "prompt": "hi"}]}""",
            ).isFailure,
        )
        assertTrue(
            SidecarScheduleCodec.decode(
                """{"type": "builtin: schedule", "schedules": [{"name": "MissingPrompt", "cron": "0 * * * *"}]}""",
            ).isFailure,
        )
    }
}
