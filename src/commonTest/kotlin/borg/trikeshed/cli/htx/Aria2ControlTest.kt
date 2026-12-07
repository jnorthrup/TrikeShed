package borg.trikeshed.cli.htx

import borg.trikeshed.lib.*
import kotlin.test.*

class Aria2ControlTest {
    /** aria2's version 1 layout, byte for byte: 2.5 pieces of 4 bytes, the first and last held. */
    @Test fun layout() {
        val control = Aria2Control.of(4, 10)
        control.wrote(0, 4)
        control.wrote(8, 2)
        assertEquals(3, control.pieces)
        assertEquals(2, control.have)
        val expected = _a[0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 4, 0, 0, 0, 0, 0, 0, 0, 10, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, 1, 0xA0, 0, 0, 0, 0].map { it.toByte() }.toByteArray()
        assertContentEquals(expected, control.encode())
        val back = assertNotNull(Aria2Control.decode(control.encode()))
        assertEquals(4, back.pieceLength); assertEquals(10L, back.totalLength)
        assertTrue(back.has(0)); assertFalse(back.has(1)); assertTrue(back.has(2))
        assertEquals(_l[4L until 8L], back.missing())
    }

    /** A piece is held only once all its bytes are written, in any order; a write across pieces counts toward each. */
    @Test fun piecesFillAcrossWrites() {
        val control = Aria2Control.of(4, 12)
        control.wrote(2, 4)
        assertEquals(0, control.have)
        control.wrote(0, 2)
        assertTrue(control.has(0)); assertFalse(control.has(1))
        control.wrote(6, 6)
        assertEquals(3, control.have)
        assertTrue(control.missing().isEmpty())
    }

    /** A torrent's control file, a version 0 one and a truncated one are not resumed from. */
    @Test fun refusesOthers() {
        val good = Aria2Control.of(4, 10).encode()
        assertNull(Aria2Control.decode(good.copyOf(good.size - 6)))
        assertNull(Aria2Control.decode(good.copyOf().also { it[1] = 0 }))
        assertNull(Aria2Control.decode(good.copyOf().also { it[9] = 20 }))
    }
}
