package borg.trikeshed.graal.subvm

import borg.trikeshed.lib.*
import borg.trikeshed.nlp.*
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.*

/** The held models themselves, where they are held. */
class StanzaRuntimeTest {
    @Test fun theModelsDrawTheRecordedTreeOverTheTokensGiven(): Unit = runBlocking {
        assumeTrue(StanzaRuntime.installed())
        val base = parsed(RecordSentences.ANSWERED); val recorded = parsed(RecordSentences.ANSWERED_STANZA)
        val stanza = StanzaRuntime()
        try {
            val read = stanza.read(base)
            assertEquals(recorded.sentences[0].dependencies.view.toSet(), read.sentences[0].dependencies.view.toSet())
            assertEquals(recorded.sentences[0].tokens.view.map { it.lemma to it.tag }, read.sentences[0].tokens.view.map { it.lemma to it.tag })
            assertEquals(base.sentences[0].tokens.view.map { _l[it.begin, it.end, it.word, it.ner] }, read.sentences[0].tokens.view.map { _l[it.begin, it.end, it.word, it.ner] })
            assertEquals("stanza.Pipeline", read.metadata!!.processor)
            assertTrue(_l["pos", "lemma", "depparse"].all { read.metadata.runtime["sha256.$it"]?.length == 64 })
            assertSame(read, stanza.read(base), "one reading serves every question")
            // The same text, two tokens joined: another base, so another reading.
            val joined = base.copy(sentences = s_[base.sentences[0].let { s -> s.copy(tokens = s.tokens.view.toList().let { t -> (listOf(t[0].copy(end = t[1].end, word = base.text.substring(t[0].begin, t[1].end))) + t.drop(2)).toSeries() }) }])
            assertEquals(base.sentences[0].tokens.size - 1, stanza.read(joined).sentences[0].tokens.size)
        } finally { stanza.close(); stanza.close() }
        assertFailsWith<IllegalStateException> { stanza.read(base) }
    }

    @Test fun aTextWithoutSentencesNeedsNoModel(): Unit = runBlocking {
        val empty = NlpDocument("", emptySeriesOf())
        assertSame(empty, StanzaRuntime().use { it.read(empty) })
    }
}
