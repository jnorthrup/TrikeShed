package borg.trikeshed.hermes

import java.io.File
import java.nio.file.Path
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The model and route a stored Hermes session resumes with, as Hermes' own `resume_route` answers (hermes-agent `a428f5344f`,
 * `persistence/gateway/routing.py`: `resume_route` and the `gateway_runtime` it calls). The answers are measured, not derived: each row
 * below went through the donor and its answer, with blanks read as unknown (this reader does not keep an empty string or the
 * spaces around a provider), is the one written here. Over 24,576 synthetic sessions (8 nested routes x 4 top-level providers x
 * base url x api mode x model x 3 columns x 8 billing providers x billing base url x lock) 7,728 differed before this reader
 * followed `resume_route` and none after; over the 201 user-visible sessions of four real `state.db` files 1 differed before.
 */
class HermesActiveSessionTest {
    private class Case(
        val label: String, val config: String, val column: String?, val billing: String?, val billingBase: String?,
        val model: String?, val provider: String?, val baseUrl: String?, val apiMode: String?,
    )

    private fun case(
        label: String, config: String, column: String?, billing: String?, billingBase: String?,
        model: String?, provider: String?, baseUrl: String?, apiMode: String?,
    ) = Case(label, config, column, billing, billingBase, model, provider, baseUrl, apiMode)

    private val cases = listOf(
        case("a nested route stamps its own model, and it beats the billing column", """{"gateway_runtime":{"provider":"nous","base_url":"https://inference-api.nousresearch.com/v1","api_mode":"chat_completions","model":"anthropic/claude-haiku-5.5"}}""", "claude-haiku-5-5", "nous", null, "anthropic/claude-haiku-5.5", "nous", "https://inference-api.nousresearch.com/v1", "chat_completions"),
        case("a nested route without a model stamp keeps the column", """{"gateway_runtime":{"provider":"nous"}}""", "col", null, null, "col", "nous", null, null),
        case("a nested route without a provider is read member by member when nothing else names a route", """{"gateway_runtime":{"base_url":"http://nu","api_mode":"chat_completions"}}""", "col", null, null, "col", null, "http://nu", "chat_completions"),
        case("a nested route with a blank provider yields to the top level", """{"gateway_runtime":{"provider":""},"provider":"tp","base_url":"http://tu"}""", "col", null, null, "col", "tp", "http://tu", null),
        case("a nested route that names a provider wins whole, billing and top level ignored", """{"gateway_runtime":{"provider":"np"},"provider":"tp","base_url":"http://tu"}""", "col", "bp", "http://bu", "col", "np", null, null),
        case("the pick in model_config beats the billing column", """{"model":"cm","provider":"tp"}""", "col", null, null, "cm", "tp", null, null),
        case("no pick: the column", """{"provider":"tp"}""", "col", null, null, "col", "tp", null, null),
        case("the top-level route", """{"provider":"tp","base_url":"http://tu","api_mode":"tm"}""", "col", "bp", null, "col", "tp", "http://tu", "tm"),
        case("the billing provider fills a missing provider beside a top-level base url", """{"base_url":"http://tu","api_mode":"chat_completions"}""", "col", " bp ", null, "col", "bp", "http://tu", "chat_completions"),
        case("the billing provider alone", """{}""", "col", "openrouter", null, "col", "openrouter", null, null),
        case("a bare auto bucket is no provider", """{}""", "col", "auto", null, "col", null, null, null),
        case("a bare AUTO bucket in capitals is no provider", """{}""", "col", "AUTO", null, "col", null, null, null),
        case("a bare custom bucket with no stored base url is no provider", """{}""", "col", "custom", null, "col", null, null, null),
        case("a bare custom bucket with a stored base url is provider custom at that url", """{}""", "col", "custom", "http://bu", "col", "custom", "http://bu", null),
        case("a bare Custom bucket beside a top-level base url keeps that url and reads as custom", """{"base_url":"http://tu"}""", "col", "Custom", "http://bu", "col", "custom", "http://tu", null),
        case("a bare custom bucket does not override a top-level provider", """{"provider":"tp"}""", "col", "custom", "http://bu", "col", "tp", null, null),
        case("billing does not fill the provider of a model it did not serve", """{"model":"cm","base_url":"http://tu"}""", "col", "bp", "http://bu", "cm", null, "http://tu", null),
        case("billing fills when the pick is the column itself", """{"model":"col","base_url":"http://tu"}""", "col", "bp", null, "col", "bp", "http://tu", null),
        case("a confirmed browser lock naming the column keeps the column", """{"model":"cm","browser_model_lock":{"confirmed":true,"model":"col"}}""", "col", "bp", null, "col", "bp", null, null),
        case("an unconfirmed lock is ignored", """{"model":"cm","browser_model_lock":{"confirmed":false,"model":"col"}}""", "col", "bp", null, "cm", null, null, null),
        case("a lock naming another model is ignored", """{"model":"cm","browser_model_lock":{"confirmed":true,"model":"other"}}""", "col", "bp", null, "cm", null, null, null),
        case("no column and no pick", """{"provider":"tp"}""", null, null, null, null, "tp", null, null),
        case("nothing at all", """{}""", null, null, null, null, null, null, null),
        case("members that are not strings read as unknown", """{"provider":5,"base_url":["x"],"api_mode":true}""", "col", null, null, "col", null, null, null),
        case("a column of blanks", """{"provider":"tp"}""", "   ", null, null, null, "tp", null, null),
    )

    @org.junit.jupiter.api.io.TempDir lateinit var directory: Path

    private class Row(val id: String, val model: String?, val config: String?, val billing: String?, val billingBase: String?)

    /** A `sessions` table of the columns the reader asks for, with or without `billing_base_url` (a store from before it). */
    private fun store(name: String, withBillingBaseUrl: Boolean, rows: List<Row>): File {
        val file = directory.resolve(name).toFile()
        DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { conn ->
            conn.createStatement().use { st ->
                st.execute(
                    "CREATE TABLE sessions (id TEXT PRIMARY KEY, source TEXT NOT NULL, model TEXT, model_config TEXT, parent_session_id TEXT, " +
                        "billing_provider TEXT, " + (if (withBillingBaseUrl) "billing_base_url TEXT, " else "") +
                        "started_at REAL NOT NULL, ended_at REAL, last_activity_at REAL, message_count INTEGER DEFAULT 0, api_call_count INTEGER DEFAULT 0, cwd TEXT)",
                )
            }
            val columns = "id, source, model, model_config, billing_provider, started_at" + if (withBillingBaseUrl) ", billing_base_url" else ""
            conn.prepareStatement("INSERT INTO sessions ($columns) VALUES (?, 'cli', ?, ?, ?, ?" + (if (withBillingBaseUrl) ", ?)" else ")")).use { ps ->
                rows.forEachIndexed { i, r ->
                    ps.setString(1, r.id); ps.setString(2, r.model); ps.setString(3, r.config); ps.setString(4, r.billing); ps.setDouble(5, 1.0 + i)
                    if (withBillingBaseUrl) ps.setString(6, r.billingBase)
                    ps.executeUpdate()
                }
            }
        }
        return file
    }

    @Test fun theModelAndRouteAreWhatResumeRouteSays() {
        val file = store("state.db", true, cases.mapIndexed { i, c -> Row("c$i", c.column, c.config, c.billing, c.billingBase) })
        val sessions = HermesActiveSession.recent(file, limit = 100).associateBy { it.id }
        val wrong = ArrayList<String>()
        cases.forEachIndexed { i, c ->
            val s = sessions["c$i"]
            val got = listOf(s?.model, s?.runtime?.provider, s?.runtime?.baseUrl, s?.runtime?.apiMode)
            val want = listOf(c.model, c.provider, c.baseUrl, c.apiMode)
            if (got != want) wrong += "${c.label}: $got, Hermes says $want"
        }
        assertTrue(wrong.isEmpty(), "${wrong.size} of ${cases.size} rows differ from resume_route:\n" + wrong.joinToString("\n"))
    }

    // what a Nous session of this machine holds: the column is the name Anthropic's API gives the model, the route stamps Nous' own
    private val nous = Row("nous", "claude-haiku-5-5", """{"gateway_runtime":{"provider":"nous","base_url":"https://inference-api.nousresearch.com/v1","api_mode":"chat_completions","model":"anthropic/claude-haiku-5.5"}}""", "nous", null)
    private val custom = Row("custom", "local-model", "{}", "custom", "http://localhost:1234/v1")
    private val plain = Row("plain", "gpt-5", """{"provider":"openai"}""", null, null)

    @Test fun aStoredSessionResumesOnTheModelItsRouteNames() {
        val sessions = HermesActiveSession.recent(store("a.db", true, listOf(plain, custom, nous)), limit = 8).associateBy { it.id }
        assertEquals("anthropic/claude-haiku-5.5", sessions.getValue("nous").model)
        assertEquals("nous", sessions.getValue("nous").runtime.provider)
        assertEquals("custom", sessions.getValue("custom").runtime.provider)
        assertEquals("http://localhost:1234/v1", sessions.getValue("custom").runtime.baseUrl)
        assertEquals("gpt-5", sessions.getValue("plain").model)
        assertEquals("openai", sessions.getValue("plain").runtime.provider)
    }

    @Test fun aStoreFromBeforeTheBillingBaseUrlColumnStillReads() {
        val sessions = HermesActiveSession.recent(store("old.db", false, listOf(plain, custom, nous)), limit = 8).associateBy { it.id }
        assertEquals(3, sessions.size)
        assertEquals("anthropic/claude-haiku-5.5", sessions.getValue("nous").model)
        assertEquals(null, sessions.getValue("custom").runtime.provider)
    }
}
