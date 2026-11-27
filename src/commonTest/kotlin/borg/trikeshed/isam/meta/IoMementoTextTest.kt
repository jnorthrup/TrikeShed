package borg.trikeshed.isam.meta

import borg.trikeshed.isam.meta.IOMemento.*
import borg.trikeshed.lib.*
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

/** Each IOMemento reads its canonical text into the type its decoder returns. */
class IoMementoTextTest {
    private fun table(): List<Triple<IOMemento, String, Any?>> = _l[
        Triple(IoBoolean, "true", true), Triple(IoBoolean, "false", false),
        Triple(IoByte, "-128", Byte.MIN_VALUE), Triple(IoByte, "127", Byte.MAX_VALUE),
        Triple(IoUByte, "255", 255.toUByte()),
        Triple(IoShort, "-32768", Short.MIN_VALUE), Triple(IoUShort, "65535", 65535.toUShort()),
        Triple(IoInt, "-2147483648", Int.MIN_VALUE), Triple(IoInt, "2147483647", Int.MAX_VALUE),
        Triple(IoUInt, "4294967295", 4294967295u),
        Triple(IoLong, "-9223372036854775808", Long.MIN_VALUE), Triple(IoLong, "9223372036854775807", Long.MAX_VALUE),
        Triple(IoULong, "18446744073709551615", ULong.MAX_VALUE),
        Triple(IoFloat, "1.5", 1.5f), Triple(IoFloat, "-0.25", -0.25f),
        Triple(IoDouble, "1.5", 1.5), Triple(IoDouble, "-2.5e-3", -0.0025), Triple(IoDouble, "10", 10.0),
        Triple(IoLocalDate, "2026-11-27", LocalDate(2026, 11, 27)),
        Triple(IoInstant, "2026-11-27T10:11:12Z", Instant.parse("2026-11-27T10:11:12Z")),
        Triple(IoInstant, "2026-11-27T10:11:12.123456789Z", Instant.parse("2026-11-27T10:11:12.123456789Z")),
        Triple(IoString, "abc", "abc"),
    ]

    @Test
    fun everyMementoReadsItsCanonicalText() {
        val failures = mutableListOf<String>()
        for ((memento, text, expected) in table()) {
            val actual = runCatching { memento.fromChars(text.toSeries()) }
            if (actual.getOrNull() != expected) failures.add("$memento \"$text\": expected $expected, got ${actual.getOrNull() ?: actual.exceptionOrNull()}")
        }
        assertEquals(emptyList(), failures)
    }
}
