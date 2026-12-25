package borg.trikeshed.procedural

import borg.trikeshed.couch.Couch
import borg.trikeshed.couch.CouchStoreFactory
import borg.trikeshed.dag.ReteNetwork
import borg.trikeshed.dag.ReteProductionRegistry
import borg.trikeshed.graal.ConfixBlackboard
import borg.trikeshed.job.CasStore
import borg.trikeshed.lib.*
import borg.trikeshed.module.ModuleContext
import borg.trikeshed.module.ModuleRouteRegistry
import borg.trikeshed.module.ModuleSupervisor
import borg.trikeshed.parse.jsonOf
import borg.trikeshed.parse.reifyMap
import borg.trikeshed.util.oroboros.CouchAttachmentGateway
import kotlinx.coroutines.*
import java.io.File
import java.nio.file.Path
import kotlin.test.*

class ProceduralModuleTest {
    @org.junit.jupiter.api.io.TempDir lateinit var directory: Path

    /** The act whole, against the table: every quotation is printed in the section it names, and no section or article is without a row. */
    @Test fun everySectionOfTheActHasARowInItsOwnWords() {
        fun plain(text: String) = text.replace(Regex("""\[p\. \d+]"""), "").replace('\u2019', '\'').replace(Regex("""\s+"""), " ")
        val act = File("docs/cgifclif/charter/act-1816-04-10.txt").readText()
        val sections = Regex("""(?m)^Sec\. (\d+)\.""").findAll(act).toList()
        assertEquals((2..23).map { "$it" }, sections.map { it.groupValues[1] })
        val starts = listOf(act.indexOf("Be it enacted")) + sections.map { it.range.first } + act.length
        val rows = charter.toList().groupBy { it.cite.substringAfter("s. ").substringBefore(" art.").toInt() }
        for (section in 1..23) {
            val text = plain(act.substring(starts[section - 1], starts[section]))
            for (row in rows[section] ?: fail("section $section has no row")) assertTrue(plain(row.quote) in text, "${row.cite}: ${row.quote}")
        }
        assertEquals((1..17).toSet(), rows.getValue(11).map { it.cite.substringAfter("art. ").toInt() }.toSet())
    }

    /** A build that puts a row in front gives every row after it another number: what was struck is still struck, and nothing else is. */
    @Test fun aStruckRowStaysStruckWhenTheNextBuildNumbersItAnew() {
        val clause = _m["cite" j "Account agreement, s. 4", "force" j "may", "from" j "depositary", "to" j "depositor", "subject" j "demand", "text" j "ask for seven days' notice"]
        val kept = ProceduralModule.document(Terms.all, ProceduralModule.change(Terms.all, _m["admit" j _l[clause], "strike" j _l[5]]))
        val next = Terms(s_[termOf(clause + mapOf("text" to "close the account"))] + Terms.all.rows)
        val read = ProceduralModule.restore(next, reifyMap(jsonOf(kept)))
        assertEquals(_l[6], (1..read.rows.size).filter { read.struck.contains(it - 1) })
        assertEquals(next.rows.size + 1, read.rows.size)
        assertEquals("ask for seven days' notice", read[read.rows.size].text)
    }

    @Test fun theModuleServesABriefAndKeepsWhatItWasGiven(): Unit = runBlocking {
        val cas = CasStore.inMemory()
        val store = CouchStoreFactory.casBacked(cas)
        val root = SupervisorJob(coroutineContext[Job])
        val ctx = ModuleContext(Couch("procedural", store, cas), ReteNetwork(), ReteProductionRegistry(), null, null, ConfixBlackboard.empty(), cas,
            CouchAttachmentGateway(store, cas), ModuleRouteRegistry(), CoroutineScope(Dispatchers.Default + root), { 1_798_126_015_000L }, directory.toFile())
        val modules = ModuleSupervisor(ctx)
        // The server hands a route the request as it came, head and all.
        suspend fun call(method: String, name: String, body: Any? = null) = ctx.routes.match("/api/procedural/$name")!!
            .route(method, "/api/procedural/$name", "$method /api/procedural/$name HTTP/1.1\r\nHost: localhost\r\n\r\n" + (body?.let { jsonOf(it) } ?: ""), null)!!
        try {
            modules.attach("borg.trikeshed.procedural.ProceduralModule")
            val matter = _m["name" j "Lewis", "text" j "The bank would not pay the deposit.", "relations" j _l[_m["instrument" j "the account", "parties" j _l[
                _m["name" j "First Bank", "roles" j _l["bank"]], _m["name" j "Ann Lewis", "roles" j _l["depositor"]]], "events" j _l["refusal"]]]]
            val brief = call("POST", "brief", matter + mapOf("for" to "Ann Lewis", "answer" to "The bank owes nothing."))
            assertEquals(200, brief.status, brief.body.toString())
            val said = reifyMap(brief.body.toString())
            assertTrue("First Bank must pay the money deposited whenever it is asked for (toward Ann Lewis)." in said["page"].toString(), said["page"].toString())
            assertEquals(_l["The bank owes nothing."], said["unsupported"])
            // The act of 1816 is on the page as what it is, expired, and with it what still imposes the duty; nobody argues from it.
            val stands = _l["3 Blackstone, Commentaries 154 (1768)", "Citizens Bank of Maryland v. Strumpf, 516 U.S. 16 (1995)"].joinToString("") { cite -> "[${(1..Terms.all.rows.size).single { Terms.all[it].cite == cite }}]" }
            for (line in _l["First Bank must pay the money deposited whenever it is asked for (toward Ann Lewis). (Bank of the United States Act 1816, s. 17; EXPIRED 1836, but the duty stands in $stands)",
                "First Bank must pay in gold and silver (toward Ann Lewis). (Bank of the United States Act 1816, s. 17; EXPIRED 1836; today see ["]) assertTrue(line in said["page"].toString(), said["page"].toString())
            val steps = (said["argues_from"] as List<*>).map { (it as Map<*, *>)["prompt"].toString() }
            assertTrue(steps.any { "First Bank must keep its promise to pay" in it } && steps.none { "gold" in it || "twelve per cent" in it }, steps.toString())

            val refused = call("POST", "brief", matter + mapOf("relations" to _l[_m["instrument" j "x", "parties" j _l[_m["name" j "Ann", "roles" j _l["landlord"]]]]]))
            assertEquals(400, refused.status)

            val rows = Terms.all.rows.size
            val grown = reifyMap(call("POST", "terms", _m["admit" j _l[_m["cite" j "Account agreement, s. 4", "force" j "may", "from" j "depositary", "to" j "depositor", "subject" j "demand", "text" j "ask for seven days' notice"]],
                "strike" j _l[1]]).body.toString())
            assertEquals(rows + 1, (grown["rows"] as List<*>).size)
            assertEquals(400, call("POST", "terms", _m["strike" j _l[9999]]).status)

            // Detached and attached again, it reads back what it was given.
            assertTrue(modules.detach("procedural"))
            assertNull(ctx.routes.match("/api/procedural/terms"))
            modules.attach("borg.trikeshed.procedural.ProceduralModule")
            assertEquals(grown, reifyMap(call("GET", "terms").body.toString()))
            assertEquals(emptyMap<String, Any?>(), reifyMap(call("GET", "criterion").body.toString())["models"])
        } finally {
            modules.drainAll()
            root.cancelAndJoin()
        }
    }
}
