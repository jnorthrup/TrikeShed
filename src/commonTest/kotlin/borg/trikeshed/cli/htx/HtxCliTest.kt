package borg.trikeshed.cli.htx

import borg.trikeshed.htx.HtxRequest
import borg.trikeshed.htx.HtxResponse
import borg.trikeshed.htx.headerValue
import borg.trikeshed.htx.htxHeaders
import borg.trikeshed.lib.ByteSeries
import borg.trikeshed.lib.j
import borg.trikeshed.lib.toArray
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The CLI against a scripted transport: what goes out on the wire, and what the user sees. */
class HtxCliTest {
    class Script(val reply: (HtxRequest, String) -> HtxResponse) {
        val requests = ArrayList<HtxRequest>()
        val bodies = ArrayList<String>()
        val out = StringBuilder()
        val err = StringBuilder()
        val host = HtxCliHost(
            transport = { request -> requests += request; val body = request.body.toArray().decodeToString(); bodies += body; reply(request, body) },
            files = null,
            system = null,
            stdio = HtxCliStdio(out = { out.append(it.decodeToString()) }, err = { err.append(it.decodeToString()) }, stdin = { null }),
        )
        suspend fun run(vararg args: String): Int = runHtxCli(args.toList(), host)
    }

    fun ok(body: String, vararg headers: Pair<String, String>) =
        HtxResponse(200, ByteSeries(body.encodeToByteArray()), htxHeaders(*headers.map { it.first j it.second }.toTypedArray()))

    @Test fun aria2cOptionsParseLikeGetoptLong() {
        val argv = Aria2Argv.parse(listOf("-x4", "--dir=/tmp/d", "-o", "a.bin", "--max-tries", "3", "http://h/f"))
        assertEquals("4", argv.last("max-connection-per-server"))
        assertEquals("/tmp/d", argv.last("dir"))
        assertEquals("a.bin", argv.last("out"))
        assertEquals("3", argv.last("max-tries"))
        assertEquals(listOf("http://h/f"), argv.operands)
        assertEquals("unrecognized option '--no-such-option'", assertFailsWith<Aria2OptionError> { Aria2Argv.parse(listOf("--no-such-option")) }.message)
    }

    @Test fun aria2SizesAbbreviateAs1024Units() {
        assertEquals("512", aria2AbbrevSize(512))
        assertEquals("1.0Ki", aria2AbbrevSize(1024))
        assertEquals("1.5Mi", aria2AbbrevSize(1536L * 1024))
    }

    @Test fun rpcModeSendsJsonRpcWithTheToken() = runTest {
        val s = Script { _, _ -> ok("""{"id":"1","jsonrpc":"2.0","result":{"enabledFeatures":["HTTPS"],"version":"1.37.0"}}""") }
        assertEquals(0, s.run("rpc", "--rpc-secret=s3cret", "getVersion"))
        assertEquals("/jsonrpc", s.requests.single().target.requestPath)
        assertTrue("\"method\":\"aria2.getVersion\"" in s.bodies.single(), s.bodies.single())
        assertTrue("\"token:s3cret\"" in s.bodies.single(), s.bodies.single())
        assertTrue("\"version\": \"1.37.0\"" in s.out, s.out.toString())
    }

    @Test fun rpcModeSpeaksXmlRpcAtSlashRpc() = runTest {
        val s = Script { _, _ ->
            ok("<?xml version=\"1.0\"?><methodResponse><params><param><value><struct><member><name>version</name><value><string>1.37.0</string></value></member></struct></value></param></params></methodResponse>")
        }
        assertEquals(0, s.run("rpc", "--rpc-url=http://localhost:6800/rpc", "getVersion"))
        assertTrue("<methodName>aria2.getVersion</methodName>" in s.bodies.single(), s.bodies.single())
        assertTrue("1.37.0" in s.out, s.out.toString())
    }

    @Test fun aria2cCommandLineIsSubmittedOverRpc() = runTest {
        val s = Script { _, body ->
            assertTrue("\"aria2.addUri\"" in body || "\"aria2.changeGlobalOption\"" in body, body)
            ok("""{"id":"1","jsonrpc":"2.0","result":"2089b05ecca3d829"}""")
        }
        assertEquals(0, s.run("--rpc-secret=s3cret", "--rpc-detach", "-d", "/tmp/dl", "http://h/f.bin"))
        val add = s.bodies.single { "aria2.addUri" in it }
        assertTrue("[\"http://h/f.bin\"]" in add, add)
        assertTrue("\"dir\":\"/tmp/dl\"" in add, add)
        assertTrue("2089b05ecca3d829" in s.out, s.out.toString())
    }

    @Test fun aria2cOptionErrorsExitWith28() = runTest {
        val s = Script { _, _ -> error("no request expected") }
        assertEquals(28, s.run("--bogus"))
        assertTrue(s.err.startsWith("aria2c: unrecognized option '--bogus'"), s.err.toString())
    }

    @Test fun ipfsCatPostsToApiV0LikeGoIpfsCmds() = runTest {
        val s = Script { _, _ -> ok("hello\n", "Content-Type" to "text/plain", "X-Stream-Output" to "1") }
        assertEquals(0, s.run("ipfs", "--api=/ip4/127.0.0.1/tcp/5001", "cat", "QmZULkCELmmk5XNfCgTnCyFgAVxBRBXyDHGGMVoLFLiXEN"))
        val request = s.requests.single()
        assertEquals(5001, request.target.authority.b)
        assertTrue(request.target.requestPath.startsWith("/api/v0/cat?arg=QmZULkCELmmk5XNfCgTnCyFgAVxBRBXyDHGGMVoLFLiXEN"), request.target.requestPath)
        assertEquals("go-ipfs-cmds/http", request.headerValue("User-Agent"))
        assertEquals("hello\n", s.out.toString())
    }

    @Test fun ipfsUnknownCommandNeverReachesTheDaemon() = runTest {
        val s = Script { _, _ -> error("no request expected") }
        assertEquals(1, s.run("ipfs", "foo"))
        assertEquals("Error: Unknown Command \"foo\"\n", s.err.toString())
        assertTrue(s.requests.isEmpty())
    }

    @Test fun ipfsDaemonErrorsPrintTheirMessage() = runTest {
        val s = Script { _, _ -> HtxResponse(500, ByteSeries("""{"Message":"invalid path \"x\"","Code":0,"Type":"error"}""".encodeToByteArray()), htxHeaders("Content-Type" j "application/json")) }
        assertEquals(1, s.run("ipfs", "--api=/ip4/127.0.0.1/tcp/5001", "cat", "x"))
        assertEquals("Error: invalid path \"x\"\n", s.err.toString())
    }

    @Test fun ipfsOptionsParseLikeGoIpfsCmds() {
        val argv = KuboArgv.parse(listOf("add", "-rQ", "--cid-version=1", "d"))
        assertEquals(listOf("add"), argv.path)
        assertTrue(argv.flag("recursive") && argv.flag("quieter"))
        assertEquals("1", argv.value("cid-version"))
        assertEquals(listOf("d"), argv.arguments)
        assertFailsWith<KuboCliError> { KuboArgv.parse(listOf("add", "--no-such-flag", "d")) }
    }

    @Test fun goJsonEscapesLikeEncodingJson() {
        assertEquals("{\"a\":\"\\u003c\\u0026\\u003e\",\"b\":[1,true,null]}", goJson(linkedMapOf("a" to "<&>", "b" to listOf(1L, true, null))))
    }

    @Test fun multipartNamesEachPartFile() {
        val body = kuboMultipart(listOf(KuboPart("d", true, ByteArray(0)), KuboPart("d/a b.txt", false, "x".encodeToByteArray())), "BOUNDARY").decodeToString()
        assertTrue("Content-Type: application/x-directory" in body, body)
        assertTrue("name=\"file\"; filename=\"d%2Fa%20b.txt\"" in body, body)
        assertTrue(body.trimEnd().endsWith("--BOUNDARY--"), body)
    }

    @Test fun apiAddressesBecomeUrls() {
        assertEquals("http://127.0.0.1:5001", kuboApiBase("/ip4/127.0.0.1/tcp/5001"))
        assertEquals("http://[::1]:5001", kuboApiBase("/ip6/::1/tcp/5001"))
    }
}
