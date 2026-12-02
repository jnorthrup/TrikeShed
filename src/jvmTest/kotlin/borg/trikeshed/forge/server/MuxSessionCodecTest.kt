package borg.trikeshed.forge.server

import borg.trikeshed.agent.modelmux.MuxCallRecord
import borg.trikeshed.agent.modelmux.MuxConversation
import borg.trikeshed.agent.modelmux.MuxMessage
import borg.trikeshed.parse.jsonOf
import borg.trikeshed.parse.reify
import kotlin.random.Random
import kotlin.test.*

/** A stored conversation comes back from its snapshot as it went in: the restart that reloads the sessions is this round trip. */
class MuxSessionCodecTest {
    private val strings = listOf("", "plain", "say \"hi\"", "back\\slash", "end\\", "line\nbreak", "tab\there", "cr\r\n", "nul\u0000x", "\u0001\u001f", "é☃", "😀", "\u2028\u2029", "</script>", "{\"a\":1}", "{", "}", "[", "\"", " lead", "trail ", "\u007f", "\uFEFF", "a\u00a0b")
    private fun text(r: Random) = strings[r.nextInt(strings.size)] + (if (r.nextBoolean()) strings[r.nextInt(strings.size)] else "")
    private fun maybe(r: Random) = if (r.nextInt(3) == 0) null else text(r)
    private fun long(r: Random) = when (r.nextInt(4)) { 0 -> 0L; 1 -> r.nextLong(1, 1_800_000_000_000); 2 -> 9_007_199_254_740_991L; else -> r.nextLong(0, 5000) }
    private fun call(r: Random) = MuxCallRecord(long(r), if (r.nextBoolean()) long(r) else null, if (r.nextBoolean()) long(r) else null, maybe(r), text(r), text(r), long(r),
        if (r.nextBoolean()) long(r) else null, text(r), maybe(r), if (r.nextBoolean()) r.nextInt(100, 600) else null, r.nextInt(0, 100000), r.nextInt(0, 100000), r.nextBoolean(),
        r.nextInt(0, 1000), r.nextInt(0, 1000), maybe(r), maybe(r))

    @Test fun aConversationSurvivesItsSnapshot() {
        val wrong = ArrayList<String>()
        for (seed in 0 until 500) {
            val r = Random(seed)
            val conversation = MuxConversation(long(r), text(r), long(r), long(r), if (r.nextBoolean()) long(r) else null, long(r), text(r), maybe(r), text(r), r.nextBoolean(),
                List(r.nextInt(0, 4)) { MuxMessage(text(r), text(r), long(r), maybe(r)) }, List(r.nextInt(0, 3)) { call(r) }, List(r.nextInt(0, 3)) { long(r) }, maybe(r), maybe(r))
            val stored = jsonOf(listOf(conversation.toWire())).encodeToByteArray()
            val back = runCatching { muxConversationFromWire((reify(stored) as List<*>)[0]) }
            if (back.getOrNull() != conversation && wrong.size < 3) wrong += "seed $seed: ${back.exceptionOrNull() ?: "differs"}"
        }
        assertEquals(emptyList(), wrong)
    }
}
