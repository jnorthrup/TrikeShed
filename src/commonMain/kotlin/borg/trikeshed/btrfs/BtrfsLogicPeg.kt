package borg.trikeshed.btrfs

import borg.trikeshed.couch.isam.ConfixIsamIsomorphism
import borg.trikeshed.cursor.*
import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.*
import borg.trikeshed.parse.confix.*
import borg.trikeshed.rdf.QuadStore

/** Peg kinds in the [BtrfsPegCache] trie: a sentence normal form, or a logic document of a [LogicSyntax] by ordinal. */
const val PEG_SENTENCE: Int = 0x200
const val PEG_LOGIC_DOCUMENT: Int = 0x100

/**
 * Pegs a logic document: each [ConfixIndexK.Sentences] normal form under its [ConfixIndexK.StructuralHash], so the same
 * assertion from CLIF, CGIF or Turtle is one trie node, and the document (LE32 source length, the source, then per
 * geometry row of [ConfixIsamIsomorphism] LE32 open, close, parent and tag ordinal) under the document's ContentId.
 */
fun BtrfsPegCache.peg(syntax: LogicSyntax, src: ByteArray, index: ConfixIndex): ContentId {
    for (sentence in index.facet(ConfixIndexK.Sentences).view) put(sentence.encodeToByteArray(), PEG_SENTENCE)
    val geometry = ConfixIsamIsomorphism.geometry(index)
    val doc = ByteArray(4 + src.size + geometry.size * 16)
    BtrfsDisk.put(doc, 0, src.size.toULong(), 4)
    src.copyInto(doc, 4)
    for (r in 0 until geometry.size) {
        val row = geometry[r]
        val at = 4 + src.size + r * 16
        BtrfsDisk.put(doc, at, (row[0] as Int).toUInt().toULong(), 4)
        BtrfsDisk.put(doc, at + 4, (row[1] as Int).toUInt().toULong(), 4)
        BtrfsDisk.put(doc, at + 8, (row[2] as Int).toUInt().toULong(), 4)
        BtrfsDisk.put(doc, at + 12, IOMemento.valueOf(row[3] as String).ordinal.toULong(), 4)
    }
    return put(doc, PEG_LOGIC_DOCUMENT + syntax.ordinal)
}

/** A pegged logic document read back through its extents into its geometry index and logic facets; no rescan. */
fun BtrfsPegCache.logicIndex(id: ContentId, store: QuadStore): ConfixIndex? {
    val syntax = kind(id)?.let { LogicSyntax.entries.getOrNull(it - PEG_LOGIC_DOCUMENT) } ?: return null
    val doc = get(id) ?: return null
    val n = BtrfsDisk.u32(doc, 0).toInt()
    BtrfsDisk.range(doc, 4, n)
    require((doc.size - 4 - n) % 16 == 0) { "Pegged logic geometry is not whole rows" }
    val src = ByteArraySeries(doc.copyOfRange(4, 4 + n))
    val schema = ConfixIsamIsomorphism.schema
    val geometry: Cursor = (doc.size - 4 - n) / 16 j { r: Int ->
        val at = 4 + n + r * 16
        schema.size j { c: Int ->
            val v = BtrfsDisk.u32(doc, at + c * 4).toInt()
            (if (c == 3) IOMemento.entries[v].name else v) j schema[c].`↺`
        }
    }
    return syntax.facets(ConfixIsamIsomorphism.index(geometry, src, Syntax.JSON), src, store)
}
