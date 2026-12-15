package borg.trikeshed.media

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class OfficeTest {
    /** Little-endian bytes, the way a zip writes them. */
    private class Bytes {
        val b = mutableListOf<Byte>()
        fun u16(v: Int) {
            b += (v and 0xff).toByte()
            b += ((v ushr 8) and 0xff).toByte()
        }

        fun u32(v: Int) {
            u16(v and 0xffff)
            u16((v ushr 16) and 0xffff)
        }

        fun text(s: String) = s.forEach { b += it.code.toByte() }
        fun array() = b.toByteArray()
    }

    /** One stored entry, its central directory and the EOCD. */
    private fun oneEntryZip(name: String = "hello.txt", data: String = "hi"): ByteArray {
        val z = Bytes()
        z.u32(0x04034b50); z.u16(20); z.u16(0); z.u16(0); z.u16(0); z.u16(0)
        z.u32(0); z.u32(data.length); z.u32(data.length); z.u16(name.length); z.u16(0)
        z.text(name)
        z.text(data)
        val cdOffset = z.b.size
        z.u32(0x02014b50); z.u16(20); z.u16(20); z.u16(0); z.u16(0); z.u16(0); z.u16(0)
        z.u32(0); z.u32(data.length); z.u32(data.length)
        z.u16(name.length); z.u16(0); z.u16(0); z.u16(0); z.u16(0); z.u32(0); z.u32(0)
        z.text(name)
        val cdSize = z.b.size - cdOffset
        z.u32(0x06054b50); z.u16(0); z.u16(0); z.u16(1); z.u16(1); z.u32(cdSize); z.u32(cdOffset); z.u16(0)
        return z.array()
    }

    @Test
    fun theCentralDirectoryIsTheIndex() {
        val zip = oneEntryZip()
        val entries = zip.zipEntries()
        assertEquals(1, entries.size)
        val e = entries[0]
        assertEquals("hello.txt", e.a)
        assertEquals(0, e.b.a) // stored
        assertEquals("hi", zip.copyOfRange(e.b.b.a, e.b.b.b).decodeToString())
    }

    @Test
    fun aBlobWithoutAnIndexIsEmpty() {
        assertEquals(0, ByteArray(50).zipEntries().size)
    }

    @Test
    fun zip64IsRefused() {
        val z = Bytes()
        z.u32(0x06054b50); z.u16(0); z.u16(0); z.u16(0xFFFF); z.u16(0xFFFF); z.u32(0); z.u32(0); z.u16(0)
        assertFailsWith<UnsupportedOperationException> { z.array().zipEntries() }
    }

    @Test
    fun ooxmlTextReadsTheRuns() {
        val doc = "<w:document><w:body><w:p><w:r><w:t>Hello</w:t></w:r></w:p>" +
            "<w:p><w:r><w:t xml:space=\"preserve\">World</w:t></w:r></w:p></w:body></w:document>"
        assertEquals("Hello\nWorld", ooxmlText(doc))
        assertEquals("a &lt; b", ooxmlText("<w:t>a &amp;lt; b</w:t>"))
        assertEquals("", ooxmlText("<w:document/>"))
    }
}
