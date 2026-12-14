package borg.trikeshed.modelica

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals

/** The class tree of a Modelica text. */
class ModelicaTest {
    @Test
    fun nestedLongAndShortClasses() {
        val source = """
            within Example;
            package P // a package
              model A
                Real x;
              equation
                x = 1;
              end A;

              model B = A;

              partial model C
                package Inner
                  record R
                  end R;
                end Inner;
              end C;
            end P;
        """.trimIndent()
        val classes = source.modelicaClasses()
        assertEquals(
            s_[
                ModelicaClass(ModelicaKind.PACKAGE, "P", "P", 0, false),
                ModelicaClass(ModelicaKind.MODEL, "A", "P.A", 1, false),
                ModelicaClass(ModelicaKind.MODEL, "B", "P.B", 1, true),
                ModelicaClass(ModelicaKind.MODEL, "C", "P.C", 1, false),
                ModelicaClass(ModelicaKind.PACKAGE, "Inner", "P.C.Inner", 2, false),
                ModelicaClass(ModelicaKind.RECORD, "R", "P.C.Inner.R", 3, false),
            ].view.toList(),
            classes.view.toList(),
        )
    }

    @Test
    fun commentsAndStringsStartNothing() {
        val source = """
            // model NotAClass end NotAClass;
            /* model AlsoNot
               end AlsoNot; */
            model Real
              String s = "model InString end InString";
            end Real;
        """.trimIndent()
        assertEquals(
            s_[ModelicaClass(ModelicaKind.MODEL, "Real", "Real", 0, false)].view.toList(),
            source.modelicaClasses().view.toList(),
        )
    }

    @Test
    fun prefixesDoNotChangeTheKind() {
        val source = """
            encapsulated package E
              pure function f
              algorithm
                ;
              end f;
              operator record Money
              end Money;
              redeclare model M
              end M;
            end E;
        """.trimIndent()
        assertEquals(
            _l["package E", "function E.f", "record E.Money", "model E.M"],
            (source.modelicaClasses() α { "${it.kind.word} ${it.path}" }).view.toList(),
        )
    }

    @Test
    fun aStrayEndPopsTheInnermost() {
        val source = "model A\nmodel B\nend A;\n"
        val classes = source.modelicaClasses()
        assertEquals(_l["A", "A.B"], (classes α { it.path }).view.toList())
    }
}
