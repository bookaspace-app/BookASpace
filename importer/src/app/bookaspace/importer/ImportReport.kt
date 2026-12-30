package app.bookaspace.importer

enum class Outcome { Created, Updated, Skipped, Failed }

/** What the run did: counts for each entity, the failures, and the judgment calls it made, which are notes. */
class ImportReport {
    class Counts {
        var fetched = 0
        var created = 0
        var updated = 0
        var skipped = 0
        var failed = 0

        fun copy() = Counts().also {
            it.fetched = fetched
            it.created = created
            it.updated = updated
            it.skipped = skipped
            it.failed = failed
        }

        /** What was counted after [before] was copied, in words. */
        fun since(before: Counts) =
            "${created - before.created} created, ${updated - before.updated} updated, ${skipped - before.skipped} skipped, ${failed - before.failed} failed"
    }

    private class Note(val count: Int = 0, val examples: List<String> = emptyList())

    class Failure(val entity: String, val key: String, val reason: String)

    private val counts = linkedMapOf<String, Counts>()
    private val notes = linkedMapOf<String, Note>()
    val failures = mutableListOf<Failure>()

    val failed: Int get() = counts.values.sumOf { it.failed }

    operator fun get(entity: String): Counts = counts.getOrPut(entity) { Counts() }

    fun fetched(entity: String, count: Int) {
        this[entity].fetched += count
    }

    fun record(entity: String, outcome: Outcome) {
        val c = this[entity]
        when (outcome) {
            Outcome.Created -> c.created++
            Outcome.Updated -> c.updated++
            Outcome.Skipped -> c.skipped++
            Outcome.Failed -> c.failed++
        }
    }

    fun fail(entity: String, key: String, reason: String) {
        record(entity, Outcome.Failed)
        failures += Failure(entity, key, reason)
    }

    /** A judgment call that was applied to the row with this [key]. The same text is counted, with a few keys as examples. */
    fun note(text: String, key: String) {
        val before = notes[text] ?: Note()
        notes[text] = Note(before.count + 1, if (before.examples.size < MAX_EXAMPLES) before.examples + key else before.examples)
    }

    /** A fact about the run that is not about one row. */
    fun info(text: String) {
        notes.putIfAbsent(text, Note())
    }

    fun render(title: String): String =
        buildString {
            appendLine(title)
            val width = maxOf(24, (counts.keys.maxOfOrNull { it.length } ?: 0) + 2)
            appendLine("Entity".padEnd(width) + listOf("fetched", "created", "updated", "skipped", "failed").joinToString("") { it.padStart(9) })
            for ((entity, c) in counts) {
                appendLine(entity.padEnd(width) + listOf(c.fetched, c.created, c.updated, c.skipped, c.failed).joinToString("") { it.toString().padStart(9) })
            }
            if (notes.isNotEmpty()) {
                appendLine()
                appendLine("Notes:")
                for ((text, note) in notes) appendLine("  - $text" + if (note.count > 0) ": ${note.count} (for example ${note.examples.joinToString(", ")})" else "")
            }
            if (failures.isNotEmpty()) {
                appendLine()
                appendLine("Failed rows:")
                for (f in failures) appendLine("  - ${f.entity} ${f.key}: ${f.reason}")
            }
        }

    private companion object {
        const val MAX_EXAMPLES = 3
    }
}
