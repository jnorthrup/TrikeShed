package borg.trikeshed.narsese

import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.*
import borg.trikeshed.parse.jsonOf
import borg.trikeshed.parse.yaml.parse as yamlOf

/**
 * The Kali lane of [switch] over the model directory of [config]: the decision head and the tokenizer, never the
 * backbone, which stays on the host GPU. The head's identity is the digests of what is loaded, so it stands without the
 * MLX worker having started. A transport failure is never answered here: [KaliUnavailable] leaves the ask to the MLX lane.
 */
fun JevaKali.Companion.open(switch: KaliSwitch, config: JevaConfig, url: String, key: String): JevaKali {
    val directory = config.model
    val configuration = jevaFile("$directory/config.yaml", JevaWeights.HEADER_BYTES).decodeToString(throwOnInvalidSequence = true)
    val settings = requireNotNull(yamlOf(configuration)["model"] as? Map<*, *>) { "Jeva config requires model mapping" }
    val tokenizerBytes = jevaFile("$directory/backbone_mlx/tokenizer.json", 64 * 1024 * 1024)
    val headBytes = jevaFile("$directory/head.pt", 512 * 1024 * 1024)
    val hidden = requireNotNull(Regex("\"hidden_size\"\\s*:\\s*(\\d+)").find(
        jevaFile("$directory/backbone_mlx/config.json", 1024 * 1024).decodeToString())?.groupValues?.get(1)?.toInt()) { "Jeva backbone has no hidden_size" }
    val head = JevaHeadTensors(JevaHead.parse(headBytes) {})
    val decision = JevaDecision(JevaDecisionConfig.from(settings), head::get, JevaMatrix(null))
    val model = JevaModel(hidden, JevaPooling.of(settings["pooling"] as? String ?: "last"), decision, head::get)
    val identity = ContentId.of(jsonOf(mapOf("config" to ContentId.of(configuration.encodeToByteArray()).hex,
        "head" to jevaDigest(headBytes) {}, "tokenizer" to jevaDigest(tokenizerBytes) {})).encodeToByteArray()).hex
    return JevaKali(model, JevaTokenizer.parse(tokenizerBytes.decodeToString(throwOnInvalidSequence = true)), config, identity,
        { _, _ -> throw KaliUnavailable("Kali cannot answer now") },
        HttpKaliTransport(url, key), requireNotNull(java.net.URI.create(url).host) { "Invalid Kali url" }, switch.sha256)
}
