package borg.trikeshed.narsese

import borg.trikeshed.lib.*
import borg.trikeshed.narsese.legacy.CuratorImpulseFeeder
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Hermes writes the curator ledger by appending a line and `.usage.json` by rewriting a file, while this process reads them. The ledger
 * reader skips a line that does not parse (`?: continue`) and the usage reader answers empty for a file that is not a JSON object, but
 * both asked `reify`, the lenient reader, which answers a record for a line cut off before its closing brace: a torn last line became an
 * impulse with the fields it had reached, and a torn file the skills before the cut.
 */
class FeederTornRecordTest {
    @org.junit.jupiter.api.io.TempDir lateinit var directory: Path

    private fun profile(): File = directory.toFile().also { File(it, "skills").mkdirs() }

    private val whole = """{"action":"archive","skill":"a","evidence":{"session_id":"s1"}}"""
    private val cut = """{"action":"archive","skill":"b","evidence":{"session_id":"s2"}"""

    @Test fun aTornLastLineOfTheCuratorLedgerIsSkipped() = runBlocking {
        val home = profile()
        File(home, "skills/.curator_ledger.jsonl").writeText("$whole\n$cut")
        val impulses = CuratorImpulseFeeder(home).loadImpulses()
        assertEquals(listOf("a"), (0 until impulses.size).map { impulses[it].subject })
    }

    @Test fun wholeLinesOfTheCuratorLedgerAreRead() = runBlocking {
        val home = profile()
        File(home, "skills/.curator_ledger.jsonl").writeText("$whole\n\n$cut}\n")
        val impulses = CuratorImpulseFeeder(home).loadImpulses()
        assertEquals(listOf("a", "b"), (0 until impulses.size).map { impulses[it].subject })
    }

    @Test fun aTornUsageFileIsNoRecords() = runBlocking {
        val home = profile()
        File(home, "skills/.usage.json").writeText("""{"a":{"use_count":1},"b":{"use_count":2}""")
        assertEquals(0, SkillUsageFeeder(home).load().size)
        File(home, "skills/.usage.json").writeText("""{"a":{"use_count":1},"b":{"use_count":2}}""")
        val records = SkillUsageFeeder(home).load()
        assertEquals(listOf("a", "b"), (0 until records.size).map { records[it].name })
    }
}
