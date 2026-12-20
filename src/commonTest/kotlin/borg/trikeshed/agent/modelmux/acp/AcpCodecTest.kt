package borg.trikeshed.agent.modelmux.acp

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals

class AcpCodecTest {
    /** The free proxy's own reply, as its fake lane sent it: every number re-encoded with a fraction. */
    @Test
    fun aReplyCountingTokensWithAFractionIsRead() {
        val reply = AcpCodec.parseResponse(
            """{"id":"free-proxy-2-3", "object":"chat.completion", "model":"free-proxy", "choices":[{"index":0.0, "message":{"role":"assistant", "content":"fake: recovered"}, "finish_reason":"stop"}], "usage":{"prompt_tokens":12.0, "completion_tokens":3.0, "total_tokens":15.0}, "created":0}""",
        )
        assertEquals("fake: recovered", reply.a)
        assertEquals(12, reply.b.a)
        assertEquals(3, reply.b.b)
    }
}
