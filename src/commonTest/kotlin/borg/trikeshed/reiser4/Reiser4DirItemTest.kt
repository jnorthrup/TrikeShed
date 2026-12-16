package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The directory items: the real leaf's compound item (cut from test.reiser4), and hand-built compound and simple items of both key widths. */
class Reiser4DirItemTest {
    fun realItem(pos: Int): Reiser4Item = Reiser4Node.parse(realLeaf().toSeries(), 32).items[pos]

    fun assertSameKey(expected: Reiser4Key, actual: Reiser4Key) = assertEquals(0, expected.compareTo(actual), "expected $expected, was $actual")

    fun textOf(entries: Series<Reiser4DirEntry>): List<String> = (entries α { it.name.text() }).toList()

    @Test
    fun theRealDirectoryItemHoldsDotAndDotDotOfTheRoot() {
        val entries = Reiser4DirItem.parse(realItem(1))
        println("real directory item: " + (entries α { "'${it.name.text()}' -> ${it.target}" }).view.joinToString("; "))
        assertEquals(_l[".", ".."], textOf(entries))
        for (e in entries.view) {
            assertEquals(42L, e.target.objectId)
            assertEquals(41L, e.target.locality)
            assertEquals(Reiser4ItemType.STAT_DATA, e.target.type)
            assertEquals(0L, e.target.offset)
        }
        assertSameKey(statKey(41, 42), entries[0].target)
    }

    @Test
    fun theEntryKeyIsAKeyOfTheImagesWidth() {
        assertEquals(Reiser4Key.LARGE_KEY_BYTES, Reiser4DirItem.parse(realItem(1))[0].target.bytes.size)
    }

    val shortAndLong = _l[
        "." j statKey(41, 42), ".." j statKey(41, 42), "a" j statKey(42, 100), "seven77" j statKey(42, 101),
        "eight---chars" j statKey(42, 102), "twenty-three-characters" j statKey(42, 103),
        "a-name-of-thirty-characters-xyz" j statKey(42, 104),
    ]

    @Test
    fun aCompoundItemOfLargeKeysAnswersEveryNameAndTarget() {
        val item = compoundDirItem(42, shortAndLong)
        val entries = Reiser4DirItem.parse(item)
        assertEquals(shortAndLong.size, entries.size)
        assertEquals(_l[".", "..", "a", "seven77", "eight---chars", "twenty-three-characters", "a-name-of-thirty-characters-xyz"], textOf(entries))
        assertEquals(_l[42L, 42L, 100L, 101L, 102L, 103L, 104L], (entries α { it.target.objectId }).toList())
        assertEquals(_l[41L, 41L, 42L, 42L, 42L, 42L, 42L], (entries α { it.target.locality }).toList())
    }

    @Test
    fun aLongNameIsASliceOfTheItemBody() {
        val item = compoundDirItem(42, shortAndLong)
        val long = Reiser4DirItem.parse(item)[6].name
        assertTrue(long.isAscii("a-name-of-thirty-characters-xyz"))
        assertEquals(31, long.size)
    }

    @Test
    fun theSmallKeyWidthReadsItsSixteenByteIdsAndFifteenCharacterNames() {
        val target = statKey(7, 55, large = false)
        val item = compoundDirItem(7, _l["." j target, "x" j target, "abcdefg" j target, "abcdefghijklmno" j target, "a-sixteen-char-name-and-more" j target], large = false)
        assertEquals(Reiser4Key.KEY_BYTES, item.key.bytes.size)
        val read = Reiser4DirItem.parse(item)
        assertEquals(_l[".", "x", "abcdefg", "abcdefghijklmno", "a-sixteen-char-name-and-more"], textOf(read))
        for (e in read.view) {
            assertEquals(Reiser4Key.KEY_BYTES, e.target.bytes.size)
            assertEquals(55L, e.target.objectId)
        }
    }

    @Test
    fun theFibrationByteOfTheKeyIsNotPartOfTheName() {
        val one = compoundDirItem(42, _l["abc" j statKey(42, 100)])
        val b = ByteArray(one.body.size) { one.body[it] }
        b[2 + 7] = 0x80.toByte() // the top byte of the ordering word, little-endian: the fibration plugin's
        assertEquals(_l["abc"], textOf(Reiser4DirItem.parse(item(one.key, COMPOUND_DIR_ID, b))))
    }

    @Test
    fun aSimpleEntryTakesItsNameFromTheItemKey() {
        val short = Reiser4DirItem.parse(simpleDirItem(42, "readme.txt", statKey(42, 100)))
        assertEquals(_l["readme.txt"], textOf(short))
        assertEquals(100L, short[0].target.objectId)
        val long = Reiser4DirItem.parse(simpleDirItem(42, "a-name-of-thirty-characters-xyz", statKey(42, 101)))
        assertEquals(_l["a-name-of-thirty-characters-xyz"], textOf(long))
        assertEquals(_l["."], textOf(Reiser4DirItem.parse(simpleDirItem(42, ".", statKey(41, 42)))))
    }

    @Test
    fun anItemThatIsNotADirectoryItemIsRefused() {
        val good = compoundDirItem(42, shortAndLong)
        assertFailsWith<IllegalArgumentException> { Reiser4DirItem.parse(Reiser4Item(good.key, 0, STATIC_STAT_DATA_ID, 0, good.body)) }
        assertFailsWith<IllegalArgumentException> { Reiser4DirItem.parse(Reiser4Item(statKey(42, 1), 0, COMPOUND_DIR_ID, 0, good.body)) }
    }

    @Test
    fun aDamagedCompoundItemIsRefusedWhole() {
        val good = compoundDirItem(42, shortAndLong)
        val b = ByteArray(good.body.size) { good.body[it] }
        // a count of 200 entries needs more header than the item has
        assertFailsWith<IllegalArgumentException> { Reiser4DirItem.parse(item(good.key, COMPOUND_DIR_ID, b.copyOf().also { it.putLe(0, 200, 2) })) }
        // the first offset inside the header table
        assertFailsWith<IllegalArgumentException> { Reiser4DirItem.parse(item(good.key, COMPOUND_DIR_ID, b.copyOf().also { it.putLe(2 + 24, 3, 2) })) }
        // the first offset past the second: entries out of order
        assertFailsWith<IllegalArgumentException> { Reiser4DirItem.parse(item(good.key, COMPOUND_DIR_ID, b.copyOf().also { it.putLe(2 + 24, b.size.toLong(), 2) })) }
        // the last (long) name loses its NUL
        assertFailsWith<IllegalArgumentException> { Reiser4DirItem.parse(item(good.key, COMPOUND_DIR_ID, b.copyOf(b.size - 1).also { it[b.size - 2] = 'z'.code.toByte() })) }
        // fewer bytes than the count word
        assertFailsWith<IllegalArgumentException> { Reiser4DirItem.parse(item(good.key, COMPOUND_DIR_ID, ByteArray(1))) }
    }

    @Test
    fun anEntryShorterThanItsKeyIdIsRefused() {
        val one = compoundDirItem(42, _l["a" j statKey(42, 100)])
        val b = ByteArray(one.body.size - 1) { one.body[it] }
        assertFailsWith<IllegalArgumentException> { Reiser4DirItem.parse(item(one.key, COMPOUND_DIR_ID, b)) }
    }
}
