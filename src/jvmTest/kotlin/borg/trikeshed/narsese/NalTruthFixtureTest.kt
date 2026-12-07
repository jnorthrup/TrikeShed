package borg.trikeshed.narsese

import borg.trikeshed.parse.reifyStrict
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

/**
 * One contract, two lanes: utils/enproof/tests/test_nal_fixture.py reads this fixture through the Python `nal` module; this
 * reads the same file through [Nal]. `Nal` keeps evidence in milli-units, so confidence and expectation agree with the closed
 * form to 1e-3 on every row and frequency to 1e-3 from one observation of derived evidence (below it the frequency is the
 * milli-unit's: [Nal]'s documented precision floor).
 */
class NalTruthFixtureTest {
    private val rows = (reifyStrict(Files.readString(Path.of("utils/enproof/fixtures/nal-truth.json"))) as Map<*, *>)["rows"] as List<*>

    private fun truth(pair: Any?): TruthCoord = (pair as List<*>).let { TruthCoord((it[0] as Number).toFloat(), (it[1] as Number).toFloat()) }

    @Test fun everyRowOfTheFixtureReadsAsItsClosedForm() {
        assertEquals(14, rows.size)
        for (value in rows) {
            val row = value as Map<*, *>
            val (t1, t2) = truth(row["t1"]) to truth(row["t2"])
            val got = Nal.truthOf(when (val rule = row["rule"]) {
                "deduction" -> Nal.deduce(t1, t2)
                "induction" -> Nal.induce(t1, t2)
                "abduction" -> Nal.abduce(t1, t2)
                else -> fail("unknown rule $rule")
            })
            val (f, c) = (row["truth"] as List<*>).map { (it as Number).toDouble() }
            val label = "${row["rule"]} ${row["t1"]} ${row["t2"]}"
            assertEquals(c, got.confidence.toDouble(), 1e-3, "$label confidence")
            assertEquals(c * (f - 0.5) + 0.5, got.expectation().toDouble(), 1e-3, "$label expectation")
            if ((row["w"] as Number).toDouble() >= 1.0) assertEquals(f, got.frequency.toDouble(), 1e-3, "$label frequency")
        }
    }
}
