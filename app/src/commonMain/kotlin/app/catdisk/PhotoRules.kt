package app.catdisk

import kotlin.math.sqrt

const val LABEL_VERSION = "1"
val labelIds = listOf("person", "car", "landscape", "water", "building", "sunset", "screenshot", "document", "animal", "food")
val labelPrompts = labelIds.associateWith { "An image showing ${if (it == "person") "one or more people" else it}" }

data class TagProposal(val category: String, val tags: List<String>, val uncertain: Boolean = false)

data class SeriesPhoto(
    val id: String,
    val capturedMs: Long?,
    val embedding: FloatArray,
    val category: String,
    val tags: List<String>,
)

data class GroupProposal(val members: List<String>, val title: String)

fun normalize(vector: FloatArray): FloatArray {
    val norm = sqrt(vector.sumOf { it.toDouble() * it })
    require(norm > 0 && norm.isFinite()) { "Invalid model embedding" }
    return FloatArray(vector.size) { (vector[it] / norm).toFloat() }
}

fun cosine(first: FloatArray, second: FloatArray): Double {
    require(first.size == second.size) { "Embedding dimensions differ" }
    return first.indices.sumOf { first[it].toDouble() * second[it] }
}

fun proposeTags(embedding: FloatArray, labels: Map<String, FloatArray>): TagProposal {
    val scores = labels.map { (id, vector) -> id to cosine(embedding, vector) }
        .filter { (_, score) -> score >= 0.20 }
        .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
    val best = scores.firstOrNull() ?: return TagProposal("other", emptyList(), uncertain = true)
    val tags = scores.takeWhile { (_, score) -> score >= best.second - 0.07 }.take(4).map { it.first }
    return TagProposal(best.first, tags)
}

fun proposeSeries(photos: List<SeriesPhoto>, formatTime: (Long) -> String): List<GroupProposal> = buildList {
    val ordered = photos.filter { it.capturedMs != null && it.category !in setOf("screenshot", "document") }
        .sortedWith(compareBy(SeriesPhoto::capturedMs, SeriesPhoto::id))
    val members = mutableListOf<SeriesPhoto>()

    fun flush() {
        if (members.size >= 2) {
            val tags = members.flatMap { it.tags.distinct() }.groupingBy { it }.eachCount().entries
                .filter { it.value > members.size / 2 }
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .take(2)
                .joinToString(" · ") { it.key.replaceFirstChar(Char::titlecase) }
            val title = tags.ifEmpty { "Photo series - ${formatTime(members.first().capturedMs!!)}" }
            add(GroupProposal(members.map(SeriesPhoto::id), title))
        }
        members.clear()
    }

    for (photo in ordered) {
        if (members.isNotEmpty() && !fitsSeries(photo, members.first(), members.last())) flush()
        members += photo
    }
    flush()
}

private fun fitsSeries(photo: SeriesPhoto, first: SeriesPhoto, previous: SeriesPhoto): Boolean {
    val time = requireNotNull(photo.capturedMs)
    return time - requireNotNull(previous.capturedMs) <= 10 * 60_000L &&
        time - requireNotNull(first.capturedMs) <= 30 * 60_000L &&
        cosine(photo.embedding, previous.embedding) >= 0.72 &&
        cosine(photo.embedding, first.embedding) >= 0.72
}
