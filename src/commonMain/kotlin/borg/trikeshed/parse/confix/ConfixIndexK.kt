@file:Suppress("NonAsciiCharacters")

package borg.trikeshed.parse.confix

import borg.trikeshed.cursor.*
import borg.trikeshed.lib.*

// ── ConfixIndexK — facet keys for ConfixIndex FacetedRow ──────────
//
// ConfixIndex = FacetedRow<ConfixIndexK> wraps the flat parse geometry
// produced by Syntax.scan / scan0 into a single faceted row.
//
// Each facet is a typed projection keyed by an OpK subclass:
//
//   Spans         → Series<Twin<Int>>     byte offsets per token
//   Tags          → Series<IOMemento>     type discriminant per token
//   Depths        → Series<Int>           nesting depth per token
//   DirectChildren → (Int) → Series<Int>  parent → child indices
//   TreeCursor    → Cursor                recursive tree of RowVec
//   KeyToChild    → (CharSequence) → Int? key name → token index
//   StructuralNodes → Series<String?>     content-addressed CID (or null for unhashed leaf)
//
// ConfixKit already references these facets; this file defines them.

sealed class ConfixIndexK<out R> : OpK<R>() {
    data object Spans          : ConfixIndexK<Series<Twin<Int>>>()
    data object Tags           : ConfixIndexK<Series<IOMemento>>()
    data object Depths         : ConfixIndexK<Series<Int>>()
    data object DirectChildren : ConfixIndexK<(Int) -> Series<Int>>()
    data object TreeCursor     : ConfixIndexK<Cursor>()
    data object KeyToChild     : ConfixIndexK<(CharSequence) -> Int?>()
    data object StructuralNodes : ConfixIndexK<Series<String?>>()
    /** Typed columns over a root array of objects; see [confixColumns]. */
    data object Columns        : ConfixIndexK<Cursor>()

    // Logic facets of a [LogicSyntax] index: row numbers and QuadStore pool codes, no copied text.
    /** Pool code of each name row's Turtle lexeme; -1 for lists, variables and logical words. */
    data object Symbols        : ConfixIndexK<Series<Int>>()
    /** The row that binds a variable occurrence (a CLIF quantifier, a CGIF defining label), or null. */
    data object Binders        : ConfixIndexK<(Int) -> Int?>()
    /** Rows read as atomic sentences: CLIF atoms, CGIF relations and typed concepts. */
    data object Atoms          : ConfixIndexK<Series<Int>>()
    /** The normal form of each asserted top-level sentence; a top-level conjunction asserts each conjunct. */
    data object Sentences      : ConfixIndexK<Series<String>>()
    /** The ContentId of each [Sentences] normal form: the CAS key shared by CLIF, CGIF and Turtle. */
    data object StructuralHash : ConfixIndexK<Series<borg.trikeshed.job.ContentId>>()
}

/**
 * Typed facet access on ConfixIndex (FacetedRow\<Any\>).
 * Prefer this over `index.b(key) as T` casts.
 */
@Suppress("UNCHECKED_CAST")
fun <R> ConfixIndex.facet(key: ConfixIndexK<R>): R = b(key as Any) as R
