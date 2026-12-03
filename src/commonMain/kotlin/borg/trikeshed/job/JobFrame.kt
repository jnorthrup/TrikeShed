package borg.trikeshed.job

import borg.trikeshed.parse.confix.ConfixDoc
import borg.trikeshed.parse.confix.cellKids
import borg.trikeshed.parse.confix.docAt
import borg.trikeshed.parse.confix.reify
import borg.trikeshed.parse.confix.row
import borg.trikeshed.parse.confix.tag
import borg.trikeshed.parse.confix.value
import borg.trikeshed.lib.size
import borg.trikeshed.lib.get

/**
 * JobFrame wraps a ConfixDoc and extracts operation, jobId, idempotencyKey.
 * Uses Confix navigation functions to read fields from the parsed document.
 */
data class JobFrame(val doc: ConfixDoc) {

    val operation: String
        get() = doc.value("operation")?.toString() ?: ""

    val jobId: JobId
        get() = JobId.of(doc.value("jobId")?.toString() ?: "")

    val idempotencyKey: String
        get() = doc.value("idempotencyKey")?.toString() ?: ""

    /** A Submit frame names its dependencies as an array of job ids; only a string element is one. (A string cell holding the array's text, `"[b, c]"`, still reads.) */
    val dependencies: List<JobId>
        get() {
            val cell = doc.docAt("dependencies") ?: return emptyList()
            if (cell.row.tag == borg.trikeshed.cursor.IOMemento.IoArray) {
                val ids = ArrayList<JobId>()
                val kids = cell.cellKids
                for (i in 0 until kids.size) {
                    val name = kids[i].reify() as? String
                    if (!name.isNullOrEmpty()) ids += JobId.of(name)
                }
                return ids
            }
            val raw = cell.reify()?.toString() ?: return emptyList()
            return if (raw.startsWith("[") && raw.endsWith("]")) {
                raw.removeSurrounding("[", "]").split(",").mapNotNull {
                    val s = it.trim().trim('"')
                    if (s.isNotEmpty()) JobId.of(s) else null
                }
            } else emptyList()
        }

    val expectedRevision: Revision?
        get() = doc.value("expectedRevision").toLongOrNullCoerce()?.let { Revision.of(it) }

    val causalKey: String
        get() = doc.value("causalKey")?.toString() ?: ""

    val sequence: Long
        get() = doc.value("sequence").toLongOrNullCoerce() ?: 0L

    val attemptId: String
        get() = doc.value("attemptId")?.toString() ?: ""
}