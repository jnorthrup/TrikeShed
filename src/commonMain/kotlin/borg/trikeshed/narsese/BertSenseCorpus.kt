package borg.trikeshed.narsese

import borg.trikeshed.cas.SectionShelf
import borg.trikeshed.lib.*
import borg.trikeshed.parse.reifyMap
import borg.trikeshed.userspace.nio.file.spi.FileOperations

/** Read existing judgments through the filesystem SPI; inference never writes to these tables. */
class BertSenseCorpus(private val files: FileOperations, private val books: String,
                      private val judgmentSuffix: String = "jev") {
    fun labels(names: Series<String>, lemmas: Set<String>? = null): Series<BertSenseLabel> {
        val labels = LinkedHashMap<Pair<String, String>, BertSenseLabel>()
        for (name in names.view) {
            require(name.matches(Regex("[A-Za-z0-9._-]+")) && name != "." && name != "..")
            val history = files.resolvePath(books, "$name.$judgmentSuffix.history")
            val directories = files.listDir(history).map { it.removeSuffix(SectionShelf.PACK) }.distinct().sorted().map { files.resolvePath(history, it) } +
                files.resolvePath(books, "$name.$judgmentSuffix")
            for (directory in directories) SectionShelf(files, directory).each { k, bytes ->
                val table = files.resolvePath(directory, "$k.json")
                for (value in (reifyMap(bytes.decodeToString())["senses"] as? List<*>).orEmpty()) {
                    val row = value as? Map<*, *> ?: continue
                    val lemma = row["lemma"] as? String ?: continue
                    if ((lemmas != null && lemma !in lemmas) || row["by"] == "bert") continue
                    val source = (row["source"] as? String)?.takeIf { it.isNotBlank() } ?: continue
                    // A later judgment replaces the earlier one even when it abstains
                    // or cannot supply a valid label. Do not revive a superseded vote.
                    labels.remove(source to lemma)
                    if (row["refused"] == true) continue
                    val sentence = row["sentence"] as? String ?: continue
                    val probabilities = row["probabilities"] as? Map<*, *> ?: continue
                    if (probabilities.isEmpty() || probabilities.any { (key, value) ->
                        key !is String || key.isBlank() || value !is Number ||
                            !value.toDouble().isFinite() || value.toDouble() !in 0.0..1.0
                    }) continue
                    val choice = probabilities.entries.maxByOrNull { (it.value as Number).toDouble() } ?: continue
                    val p = (choice.value as Number).toDouble()
                    if (choice.key == SenseMemory.NONE || p == 0.0 || probabilities.values.count { (it as Number).toDouble() == p } != 1 ||
                        sentence.length > 16_384) continue
                    // Current tables retain the provider's explicit selected sense. A
                    // contradictory or malformed selection is not evidence for the
                    // probability maximum (nor for the selected alternative).
                    // Older probability-only rows retain their existing interpretation.
                    if (row.containsKey("sense") && row["sense"] != choice.key) continue
                    // Latest generation, then active tables win for the same original source.
                    labels[source to lemma] = BertSenseLabel(source, choice.key as String,
                        BertToken(lemma, sentence), table)
                }
            }
        }
        return labels.values.toList().toSeries()
    }

    /** Retain prior readings and judgments by rename, without copying a corpus or deleting it. */
    fun retain(name: String, revision: String, judgmentSuffixes: Series<String> = s_[judgmentSuffix]): Series<String> {
        require(name.matches(Regex("[A-Za-z0-9._-]+")) && name != "." && name != "..")
        require(revision.matches(Regex("[A-Za-z0-9-]+")))
        val retained = ArrayList<String>()
        for (suffix in (s_["readings"] + judgmentSuffixes).view) {
            require(suffix.matches(Regex("[A-Za-z0-9._-]+")) && suffix != "." && suffix != "..")
            val source = files.resolvePath(books, "$name.$suffix")
            val pack = source + SectionShelf.PACK
            if (!files.exists(source) && !files.exists(pack)) continue
            val history = files.resolvePath(books, "$name.$suffix.history")
            files.mkdirs(history)
            val destination = files.resolvePath(history, revision)
            if (files.exists(source)) files.move(source, destination)
            if (files.exists(pack)) files.move(pack, destination + SectionShelf.PACK)
            retained.add(destination)
        }
        return retained.toSeries()
    }
}
