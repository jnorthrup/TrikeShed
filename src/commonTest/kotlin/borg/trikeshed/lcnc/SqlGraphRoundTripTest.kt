package borg.trikeshed.lcnc

import borg.trikeshed.lib.*
import borg.trikeshed.parse.kursive.sql.*
import kotlin.test.*

/** A statement drawn as a graph and lowered again says what it said: [SqlGraph.lift] and [SqlGraph.lower] are the two halves of one codec. */
class SqlGraphRoundTripTest {
    private fun parsed(sql: String): SelectStmt = assertNotNull(SqlParser.parse(sql.toSeries()), sql)

    private fun back(sql: String): Pair<SelectStmt, SelectStmt> = parsed(sql).let { it to SqlGraph.lower(SqlGraph.lift(it)) }

    @Test fun aStatementReadsBackAsItself() {
        for (sql in listOf(
            "SELECT a, b FROM t",
            "SELECT a FROM t WHERE a = 1 AND b <> 'x'",
            "SELECT 'it''s' FROM t",
            "SELECT t.a AS z FROM t JOIN u ON t.k = u.k",
            "SELECT count(*) FROM t GROUP BY a HAVING count(*) > 2",
            "SELECT a FROM t ORDER BY 1",
            "SELECT a FROM t LIMIT 5 OFFSET 2",
            "SELECT a ->> 'k' FROM t",
        )) {
            val (was, now) = back(sql)
            assertEquals(was.render(), now.render(), sql)
            assertEquals(SqlGraph.signature(was), SqlGraph.signature(now), sql)
        }
    }

    /** A literal's lexeme is part of the statement (its receipt hashes it); a double's `toString` is not the lexeme past 17 digits. */
    @Test fun aDecimalLiteralKeepsEveryDigitItWasWrittenWith() {
        for (sql in listOf(
            "SELECT 1.5, 2.0, 0.25 FROM t",
            "SELECT 12345678.5 FROM t",
            "SELECT 0.00012 FROM t",
            "SELECT 123456789012345678.5 FROM t",
            "SELECT 0.1234567890123456789 FROM t",
            "SELECT 100000000000000000000.25 FROM t",
            "SELECT a FROM t WHERE x = 123456789012345678.5",
        )) {
            val (was, now) = back(sql)
            assertEquals(was.render(), now.render(), sql)
            assertEquals(SqlGraph.signature(was), SqlGraph.signature(now), sql)
        }
    }

    @Test fun aStatementTheGraphCannotSayIsRefusedNotChanged() {
        for (sql in listOf("SELECT 1", "SELECT a FROM t WHERE a IN (1, 2)", "SELECT a FROM t UNION ALL SELECT b FROM u")) {
            val stmt = parsed(sql)
            assertFailsWith<SqlGraphError>(sql) { SqlGraph.lift(stmt) }
        }
    }
}
