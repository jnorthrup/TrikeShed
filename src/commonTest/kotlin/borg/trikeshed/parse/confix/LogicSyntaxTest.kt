package borg.trikeshed.parse.confix

import borg.trikeshed.cursor.IOMemento
import borg.trikeshed.lib.*
import borg.trikeshed.rdf.QuadStore
import borg.trikeshed.rdf.TurtleRdf
import kotlin.test.*

class LogicSyntaxTest {
    fun src(text: String): Series<Byte> = ByteArraySeries(text.encodeToByteArray())
    fun sentences(syntax: LogicSyntax, text: String, store: QuadStore = QuadStore()): Series<String> =
        syntax.index(src(text), store).facet(ConfixIndexK.Sentences)

    @Test fun clifScansListsTokensAndStringsWithoutComments() {
        val (_, flat) = LogicSyntax.CLIF.scan0(src("(Cat 'a (b)' \"x y\" 42) /* (hidden) */"))
        assertEquals(s_[IOMemento.IoArray, IOMemento.IoString, IOMemento.IoString, IOMemento.IoString, IOMemento.IoLong].view.toList(),
            flat.tags.view.toList())
        assertEquals(s_[0, 1, 1, 1, 1].view.toList(), flat.depths.view.toList())
        assertEquals(_l[0, 21], _l[flat.spans[0].a, flat.spans[0].b])
        assertEquals(_l[5, 11], _l[flat.spans[2].a, flat.spans[2].b])
    }

    @Test fun faultsAreUnbalancedOrUnterminated() {
        for (text in s_["(a))", "((a)", "(a 'b)", "/* (a)", "(a]"].view)
            assertFailsWith<IllegalArgumentException>(text) { LogicSyntax.CLIF.scan0(src(text)) }
        for (text in s_["[Cat: *x", "[Cat)", "(On ?x)"].view)
            assertFailsWith<IllegalArgumentException>(text) { LogicSyntax.CGIF.index(src(text), QuadStore()).facet(ConfixIndexK.Sentences) }
    }

    @Test fun clifNormalFormRenamesBindersAndSplitsTopLevelConjunctions() {
        val store = QuadStore()
        val s = sentences(LogicSyntax.CLIF, """
            (cl:text deontic-root
              (forall (x y p) (iff (burden x y p) (claim y x p)))
              (and (Cat Yojo) (Mat m1)))
        """, store)
        assertEquals(s_["(forall (?0 ?1 ?2) (iff (<burden> ?0 ?1 ?2) (<claim> ?1 ?0 ?2)))", "(<Cat> <Yojo>)", "(<Mat> <m1>)"].view.toList(),
            s.view.toList())
        assertEquals(sentences(LogicSyntax.CLIF, "(forall (a b c) (iff (burden a b c) (claim b a c)))")[0], s[0])
        assertTrue((0 until store.terms).any { store.lexeme(it) == "<burden>" })
    }

    @Test fun restrictedAndNestedQuantifiersNormalize() {
        assertEquals(sentences(LogicSyntax.CLIF, "(exists (x) (exists (y) (and (Cat x) (and (Mat y) (On x y)))))")[0],
            sentences(LogicSyntax.CLIF, "(exists ((x Cat) (y Mat)) (On x y))")[0])
        assertEquals("(forall (?0) (if (<Cat> ?0) (<Mammal> ?0)))", sentences(LogicSyntax.CLIF, "(forall ((x Cat)) (Mammal x))")[0])
    }

    @Test fun aPropositionInAnArgumentIsInNormalForm() {
        val rule = sentences(LogicSyntax.CLIF, "(asserts d (that (forall (x) (if (Cat x) (Mammal x)))))")[0]
        assertEquals("(<asserts> <d> (that (forall (?0) (if (<Cat> ?0) (<Mammal> ?0)))))", rule)
        assertEquals(rule, sentences(LogicSyntax.CLIF, "(asserts d (that (forall (y) (if (Cat y) (Mammal y)))))")[0])
        assertEquals("(forall (?0) (if (<Cat> ?0) (<burden> ?0 <God> (that (<pursue> ?0 <good>)))))",
            sentences(LogicSyntax.CLIF, "(forall (x) (if (Cat x) (burden x God (that (pursue x good)))))")[0])
        assertEquals("(forall (?0) (<power> <court> (that ?0)))", sentences(LogicSyntax.CLIF, "(forall (p) (power court (that p)))")[0])
    }

    @Test fun cgifGraphsAndClifSentencesShareStructuralHashes() {
        val pairs = s_[
            "[Cat: *x] [Mat: *y] (On ?x ?y)" j "(exists (a b) (and (Cat a) (Mat b) (On a b)))",
            "[Cat] (Sleeps Yojo)" j "(exists (x) (and (Cat x) (Sleeps Yojo)))",
            "~[[Cat: *x] (On ?x m1)]" j "(not (exists (x) (and (Cat x) (On x m1))))",
            "[Cat: Yojo] (On Yojo m1)" j "(and (Cat Yojo) (On Yojo m1))",
            "~[Cat: Yojo]" j "(not (Cat Yojo))",
        ]
        for ((cgif, clif) in pairs.view) {
            val store = QuadStore()
            assertEquals(LogicSyntax.CLIF.index(src(clif), store).facet(ConfixIndexK.StructuralHash).view.toList(),
                LogicSyntax.CGIF.index(src(cgif), store).facet(ConfixIndexK.StructuralHash).view.toList(), cgif)
        }
    }

    @Test fun groundTurtleTriplesShareTheBinaryAtomsKey() {
        val triple = TurtleRdf.parse("<http://ex/Yojo> <http://ex/on> <http://ex/m1> .").triples.single()
        val clif = LogicSyntax.CLIF.index(src("(\"http://ex/on\" http://ex/Yojo \"http://ex/m1\")"), QuadStore())
        val cgif = LogicSyntax.CGIF.index(src("(\"http://ex/on\" \"http://ex/Yojo\" \"http://ex/m1\")"), QuadStore())
        assertEquals(triple.normalForm(), clif.facet(ConfixIndexK.Sentences)[0])
        assertEquals(clif.facet(ConfixIndexK.StructuralHash)[0], cgif.facet(ConfixIndexK.StructuralHash)[0])
        val literal = TurtleRdf.parse("<http://ex/Yojo> <http://ex/name> \"Yojo\" .").triples.single()
        assertEquals(literal.normalForm(), sentences(LogicSyntax.CLIF, "(\"http://ex/name\" \"http://ex/Yojo\" 'Yojo')")[0])
    }

    @Test fun bindersSymbolsAndAtomsAreRowFacets() {
        val store = QuadStore()
        val index = LogicSyntax.CGIF.index(src("[Cat: *x] (On ?x m1)"), store)
        val tags = index.facet(ConfixIndexK.Tags)
        val spans = index.facet(ConfixIndexK.Spans)
        val text = "[Cat: *x] (On ?x m1)"
        fun row(t: String) = (0 until tags.size).first { text.substring(spans[it].a, spans[it].b + 1) == t }
        val binders = index.facet(ConfixIndexK.Binders)
        assertEquals(row("*x"), binders(row("?x")))
        assertNull(binders(row("m1")))
        val symbols = index.facet(ConfixIndexK.Symbols)
        assertEquals(store.intern("<m1>"), symbols[row("m1")])
        assertEquals(-1, symbols[row("?x")])
        assertEquals(s_[row("[Cat: *x]"), row("(On ?x m1)")].view.toSet(), index.facet(ConfixIndexK.Atoms).view.toSet())
    }
}
