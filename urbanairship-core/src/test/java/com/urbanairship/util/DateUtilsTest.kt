/* Copyright Airship and Contributors */
package com.urbanairship.util

import android.util.Log
import com.urbanairship.AirshipLogHandler
import com.urbanairship.UALog
import com.urbanairship.util.DateUtils.createIso8601TimeStamp
import com.urbanairship.util.DateUtils.parseIso8601
import java.text.ParseException
import java.text.SimpleDateFormat
import java.time.Instant
import org.junit.Assert
import org.junit.Test

public class DateUtilsTest {

    @Test(expected = ParseException::class)
    public fun testParseNullStringException() {
        parseIso8601(null)
    }

    @Test(expected = ParseException::class)
    public fun testParseEmptyStringException() {
        parseIso8601("")
    }

    @Test(expected = ParseException::class)
    public fun testParseInvalidStringException() {
        parseIso8601("wat")
    }

    @Test(expected = ParseException::class)
    public fun testParseTrailingGarbageRejected() {
        // The entire string must be consumed.
        parseIso8601("2015-04-01T12:00:00 trailing")
    }

    @Test
    public fun testParseInvalidStringDefaultValue() {
        Assert.assertEquals(Instant.ofEpochMilli(-1), parseIso8601("wat", Instant.ofEpochMilli(-1)))
        Assert.assertEquals(Instant.ofEpochMilli(-2), parseIso8601("", Instant.ofEpochMilli(-2)))
        Assert.assertEquals(Instant.ofEpochMilli(-3), parseIso8601(null, Instant.ofEpochMilli(-3)))
    }

    @Test
    public fun testParseFullTimestamp() {
        Assert.assertEquals(Instant.ofEpochMilli(1427889600000), parseIso8601("2015-04-01T12:00:00"))
        Assert.assertEquals(Instant.ofEpochMilli(1427889600000), parseIso8601("2015-04-01 12:00:00"))
    }

    @Test
    public fun testParseFractionalSeconds() {
        // ISO 8601: the fractional part is a decimal fraction of a second.
        // .5 / .50 / .500 all mean 500ms, not 5/50/500ms-as-int.
        Assert.assertEquals(Instant.ofEpochMilli(1689012646500), parseIso8601("2023-07-10T18:10:46.5"))
        Assert.assertEquals(Instant.ofEpochMilli(1689012646500), parseIso8601("2023-07-10T18:10:46.50"))
        Assert.assertEquals(Instant.ofEpochMilli(1689012646500), parseIso8601("2023-07-10T18:10:46.500"))
        // .203 -> 203ms past the second
        Assert.assertEquals(Instant.ofEpochMilli(1689012646203), parseIso8601("2023-07-10T18:10:46.203"))
        // .12 -> 120ms past the second
        Assert.assertEquals(Instant.ofEpochMilli(1689012646120), parseIso8601("2023-07-10T18:10:46.12"))
        // .00 / .000 -> exactly on the second
        Assert.assertEquals(Instant.ofEpochMilli(1672308930000), parseIso8601("2022-12-29T10:15:30.00"))
        Assert.assertEquals(Instant.ofEpochMilli(1672308930000), parseIso8601("2022-12-29T10:15:30.000"))
    }

    @Test
    public fun testParseZuluSuffix() {
        Assert.assertEquals(Instant.ofEpochMilli(1427889600000), parseIso8601("2015-04-01T12:00:00Z"))
        Assert.assertEquals(Instant.ofEpochMilli(1689012646203), parseIso8601("2023-07-10T18:10:46.203Z"))
    }

    @Test
    public fun testParseZoneOffset() {
        // 12:00 UTC == 07:00 EST
        Assert.assertEquals(Instant.ofEpochMilli(1427889600000), parseIso8601("2015-04-01T07:00:00-05:00"))
        Assert.assertEquals(Instant.ofEpochMilli(1427889600000), parseIso8601("2015-04-01T07:00:00-0500"))
        // 12:00 UTC == 17:30 IST (+05:30)
        Assert.assertEquals(Instant.ofEpochMilli(1427889600000), parseIso8601("2015-04-01T17:30:00+05:30"))
    }

    /**
     * `parseRetryAfter` tries [parseIso8601] before `parseHttpDate`, so an HTTP-date must not
     * be parseable as ISO 8601 or the wrong instant wins.
     */
    @Test
    public fun testParseIso8601RejectsHttpDate() {
        val fallback = Instant.ofEpochMilli(-1)
        Assert.assertEquals(fallback, parseIso8601("Mon, 10 Jul 2023 18:10:46 GMT", fallback))
        Assert.assertEquals(fallback, parseIso8601("Monday, 10-Jul-23 18:10:46 GMT", fallback))
        Assert.assertEquals(fallback, parseIso8601("Mon Jul 10 18:10:46 2023", fallback))
    }

    @Test
    public fun testParsePartialTime() {
        // Hour only
        Assert.assertEquals(Instant.ofEpochMilli(1427889600000), parseIso8601("2015-04-01T12"))
        Assert.assertEquals(Instant.ofEpochMilli(1427889600000), parseIso8601("2015-04-01 12"))
        // Hour + minute
        Assert.assertEquals(Instant.ofEpochMilli(1427889600000), parseIso8601("2015-04-01T12:00"))
    }

    @Test
    public fun testParseDateOnly() {
        Assert.assertEquals(Instant.ofEpochMilli(1427846400000), parseIso8601("2015-04-01"))
    }

    @Test
    public fun testParseYearAndMonth() {
        Assert.assertEquals(Instant.ofEpochMilli(1427846400000), parseIso8601("2015-04-01"))
        Assert.assertEquals(Instant.ofEpochMilli(1427846400000), parseIso8601("2015-04-01T00:00:00"))
        Assert.assertEquals(Instant.ofEpochMilli(1425168000000), parseIso8601("2015-03"))
        Assert.assertEquals(Instant.ofEpochMilli(1420070400000), parseIso8601("2015"))
    }

    @Test
    public fun testParseHttpDateImfFixdate() {
        // RFC 7231 §7.1.1.1 IMF-fixdate (preferred form)
        Assert.assertEquals(Instant.ofEpochMilli(1689012646000), DateUtils.parseHttpDate("Mon, 10 Jul 2023 18:10:46 GMT"))
    }

    @Test
    public fun testParseHttpDateRfc850() {
        // RFC 850 obsolete form, still supported per RFC 7231
        Assert.assertEquals(Instant.ofEpochMilli(1689012646000), DateUtils.parseHttpDate("Monday, 10-Jul-23 18:10:46 GMT"))
    }

    @Test
    public fun testParseHttpDateAsctime() {
        // asctime obsolete form, still supported per RFC 7231
        Assert.assertEquals(Instant.ofEpochMilli(1689012646000), DateUtils.parseHttpDate("Mon Jul 10 18:10:46 2023"))
    }

    @Test(expected = ParseException::class)
    public fun testParseHttpDateRejectsIso8601() {
        DateUtils.parseHttpDate("2023-07-10T18:10:46Z")
    }

    @Test
    public fun testCreateTimeStamp() {
        Assert.assertEquals("2015-04-01T12:00:00Z", createIso8601TimeStamp(Instant.ofEpochMilli(1427889600000)))
        Assert.assertEquals("1970-01-01T00:00:00Z", createIso8601TimeStamp(Instant.ofEpochMilli(0)))
        Assert.assertEquals("1969-12-31T23:59:59Z", createIso8601TimeStamp(Instant.ofEpochMilli(-1)))
    }

    @Test
    public fun testCreateTimeStampWithMillis() {
        Assert.assertEquals(
            "2023-07-10T18:10:46.203Z",
            createIso8601TimeStamp(Instant.ofEpochMilli(1689012646203), includeMillis = true)
        )
        Assert.assertEquals(
            "1970-01-01T00:00:00.000Z",
            createIso8601TimeStamp(Instant.ofEpochMilli(0), includeMillis = true)
        )
        // Round-trip: parse -> format with millis preserves precision.
        val original = "2024-01-15T08:30:45.123Z"
        Assert.assertEquals(original, createIso8601TimeStamp(parseIso8601(original), includeMillis = true))
    }

    @Test
    public fun testCreateTimeStampNoMillisDefault() {
        // Default omits millis even when the input has sub-second precision.
        Assert.assertEquals("2023-07-10T18:10:46Z", createIso8601TimeStamp(Instant.ofEpochMilli(1689012646203)))
    }

    /**
     * Guards the pattern lists against a letter the platform rejects. Such a pattern is
     * skipped at runtime rather than thrown, so without this check it would ship as a
     * silently missing input form instead of a build failure.
     *
     * This runs on the JVM, so it catches a malformed pattern, not a device-specific one:
     * `SimpleDateFormat` accepts a different set of letters per API level and the JVM's set
     * matches none of them exactly. Letters accepted from API 23 up: `DEFGHKLMSWZadhkmswyz`;
     * `X`, `Y` and `u` additionally require API 24.
     */
    @Test
    public fun testEveryDeclaredPatternBuilds() {
        Assert.assertEquals(
            DateUtils.ISO_8601_PATTERNS,
            DateUtils.formats(DateUtils.ISO_8601_PATTERNS).map { it.toPattern() }
        )
        Assert.assertEquals(
            DateUtils.HTTP_DATE_PATTERNS,
            DateUtils.formats(DateUtils.HTTP_DATE_PATTERNS).map { it.toPattern() }
        )
    }

    /**
     * [DateUtils.formats] is what builds the parse lists, so driving it with the declared
     * patterns is what pins their leniency: a pattern the platform rejects is dropped and
     * the rest still build.
     */
    @Test
    public fun testRejectedPatternIsSkippedNotThrown() {
        // `b` is not a SimpleDateFormat pattern letter on any API level.
        for (patterns in listOf(DateUtils.ISO_8601_PATTERNS, DateUtils.HTTP_DATE_PATTERNS)) {
            Assert.assertEquals(
                patterns,
                DateUtils.formats(patterns + "bbbb").map { it.toPattern() }
            )
        }
    }

    /**
     * Logging a skipped pattern must not throw either. [UALog.logHandler] is public and the
     * handler is invoked unguarded, so an integrator's handler can throw where [DateUtils]
     * builds its formats — during class initialization, where nothing may escape.
     */
    @Test
    public fun testThrowingLogHandlerDoesNotEscape() {
        val handler = UALog.logHandler
        val level = UALog.logLevel
        UALog.logHandler = AirshipLogHandler { _, _, _, _ -> throw RuntimeException("handler") }
        UALog.logLevel = Log.VERBOSE
        try {
            Assert.assertEquals(emptyList<SimpleDateFormat>(), DateUtils.formats(listOf("bbbb")))
        } finally {
            UALog.logHandler = handler
            UALog.logLevel = level
        }
    }
}
