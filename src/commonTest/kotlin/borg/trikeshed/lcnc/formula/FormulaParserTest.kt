package borg.trikeshed.lcnc.formula

import kotlin.test.*

/** The formula parser accepts the language it documents and refuses what is not in it. */
class FormulaParserTest {
    private fun eval(source: String, row: Map<String, Any?> = emptyMap()): Any? = FormulaParser(source).parse().eval { row[it] }

    @Test fun literalsFunctionsAndPropertiesEvaluate() {
        assertEquals(1.5, eval("1.5"))
        assertEquals("abc", eval("\"abc\""))
        assertEquals(true, eval("true"))
        assertEquals(1.0, eval("if(true, 1, 2)"))
        assertEquals(2.0, eval("if(0, 1, 2)"))
        assertEquals("v", eval("prop(\"Name\")", mapOf("Name" to "v")))
    }

    @Test fun aStringThatIsNeverClosedIsRefused() {
        for (source in listOf("\"abc", "prop(\"Name", "if(true, \"yes, 2)")) {
            assertFailsWith<IllegalArgumentException>(source) { FormulaParser(source).parse() }
        }
    }

    @Test fun whatIsNotInTheLanguageIsRefused() {
        for (source in listOf("", "1.2.3", "prop(1)", "if(true, 1)", "unknown", "nothing(1)", "1 2", "(1)")) {
            assertFailsWith<IllegalArgumentException>(source) { FormulaParser(source).parse() }
        }
    }
}
