package borg.trikeshed.couch

import kotlin.test.*

/**
 * A map function that reads a document through a JS path sees the document as stored. The document was turned into JSON text
 * by joining strings, so a quote, a backslash or a control character in one field changed what the others said: a name that
 * held a quote was cut at it, and a quote anywhere in the document hid every key.
 */
class ViewServerJsPathTest {
    private val view = ViewDefinition("d", "v", MapFunction.Emit(KeyExpr.JsPathExpr("name"), ValueExpr.Const(1)))

    private fun keyOf(id: String = "a", name: String = "Ada", note: String = "plain"): Any? {
        val result = ViewServer().execute(view, listOf(Document(id, listOf(Field("note", note), Field("name", name)))))
        assertEquals(1, result.size)
        return result[0].key
    }

    @Test fun aPlainDocumentIsRead() = assertEquals("Ada", keyOf())

    @Test fun aQuoteInAnotherFieldDoesNotHideTheKey() = assertEquals("Ada", keyOf(note = "she said \"hi\""))

    @Test fun aQuoteInTheDocumentIdDoesNotHideTheKey() = assertEquals("Ada", keyOf(id = "a\"b"))

    @Test fun theKeyIsTheFieldWhateverItHolds() {
        for (name in listOf("O\"Neil", "C:\\temp\\x", "a\nb", "a\tb", "back\\tslash", "\u00e9 \u2713 \uD83D\uDE00")) assertEquals(name, keyOf(name = name), name)
    }
}
