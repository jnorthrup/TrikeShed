package borg.trikeshed.modelica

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
            listOf(
                ModelicaClass("package", "P", "P", 0, false),
                ModelicaClass("model", "A", "P.A", 1, false),
                ModelicaClass("model", "B", "P.B", 1, true),
                ModelicaClass("model", "C", "P.C", 1, false),
                ModelicaClass("package", "Inner", "P.C.Inner", 2, false),
                ModelicaClass("record", "R", "P.C.Inner.R", 3, false),
            ),
            classes,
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
        assertEquals(listOf(ModelicaClass("model", "Real", "Real", 0, false)), source.modelicaClasses())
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
            listOf("package E", "function E.f", "record E.Money", "model E.M"),
            source.modelicaClasses().map { "${it.kind} ${it.path}" },
        )
    }

    @Test
    fun aStrayEndPopsTheInnermost() {
        val source = "model A\nmodel B\nend A;\n"
        val classes = source.modelicaClasses()
        assertEquals(listOf("A", "A.B"), classes.map { it.path })
    }
}
