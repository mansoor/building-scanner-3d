package com.buildingscanner.core.semantics

import com.buildingscanner.core.math.Vec3
import com.buildingscanner.core.model.Category
import com.buildingscanner.core.model.SceneObject
import com.buildingscanner.core.model.Storey

/** One sighting of an object: what was recognised, where it is, and which photo showed it. */
class Observation(
    val detection: Detection,
    val located: Located,
    val keyframeId: String,
    val areaId: String?,
)

/**
 * The same sofa is seen in many photos. This groups sightings that are the same kind of thing
 * at the same place into one object, so the inventory counts each thing once.
 */
object ObjectMerger {
    private class Cluster(first: Observation) {
        val members = arrayListOf(first)
        var center = first.located.center
        val category = first.detection.category

        fun add(o: Observation) {
            members.add(o)
            var sum = Vec3.ZERO
            var weight = 0f
            for (m in members) {
                // Closer sightings are more precise.
                val w = m.detection.confidence / (1f + m.located.distance)
                sum += m.located.center * w
                weight += w
            }
            center = sum / weight
        }

        fun largestFootprint(): Float = members.maxOf { maxOf(it.located.size.x, it.located.size.z) }
    }

    fun merge(observations: List<Observation>, storeys: List<Storey>): List<SceneObject> {
        val clusters = ArrayList<Cluster>()
        for (o in observations.sortedByDescending { it.detection.confidence }) {
            val match = clusters
                .filter { it.category == o.detection.category }
                .filter { c ->
                    val radius = mergeRadius(c.category, maxOf(c.largestFootprint(), o.located.size.x, o.located.size.z))
                    val d = c.center.distanceTo(o.located.center)
                    d <= radius && (d <= 0.25f || labelsAgree(c.category, c.members.first().detection.label, o.detection.label))
                }
                .minByOrNull { it.center.distanceTo(o.located.center) }
            if (match != null) match.add(o) else clusters.add(Cluster(o))
        }

        val counters = HashMap<String, Int>()
        return clusters
            .sortedWith(compareBy({ Category.OBJECT_CATEGORIES.indexOf(it.category) }, { it.center.y }, { it.center.x }))
            .map { c ->
                val n = (counters[c.category] ?: 0) + 1
                counters[c.category] = n
                val best = c.members.maxByOrNull { it.detection.confidence }!!
                val label = c.members.groupBy { normalize(it.detection.label) }
                    .maxWithOrNull(compareBy({ it.value.size }, { g -> g.value.maxOf { it.detection.confidence } }))!!
                    .value.first().detection.label
                val attributes = LinkedHashMap<String, String>()
                for (m in c.members.sortedByDescending { it.detection.confidence }) {
                    for ((k, v) in m.detection.attributes) attributes.putIfAbsent(k, v)
                }
                var miss = 1f
                for (m in c.members) miss *= (1f - m.detection.confidence.coerceIn(0f, 0.95f))
                val sizes = c.members.map { it.located.size }
                SceneObject(
                    id = "${c.category}_$n",
                    category = c.category,
                    label = label,
                    areaId = c.members.mapNotNull { it.areaId }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key,
                    storeyId = storeyFor(storeys, c.center.y),
                    center = c.center.toList(),
                    size = listOf(typical(sizes.map { it.x }), typical(sizes.map { it.y }), typical(sizes.map { it.z })),
                    normal = best.located.normal?.toList(),
                    confidence = (1f - miss).coerceIn(0f, 0.99f),
                    attributes = attributes,
                    observations = c.members.size,
                    keyframes = c.members.map { it.keyframeId }.distinct(),
                    source = "ai",
                )
            }
    }

    /**
     * Adds staircases found from the shape of the scan. A staircase the photos also showed is kept
     * once, with the details from both.
     */
    fun combineWithGeometry(aiObjects: List<SceneObject>, geometryStairs: List<SceneObject>): List<SceneObject> {
        if (geometryStairs.isEmpty()) return aiObjects
        val remaining = aiObjects.toMutableList()
        val merged = geometryStairs.map { g ->
            val same = remaining.filter {
                it.category == Category.STAIRS && Vec3.of(it.center).distanceTo(Vec3.of(g.center)) < 2.5f
            }
            remaining.removeAll(same)
            if (same.isEmpty()) g else g.copy(
                attributes = same.flatMap { it.attributes.entries }.associate { it.key to it.value } + g.attributes,
                keyframes = same.flatMap { it.keyframes }.distinct(),
                observations = g.observations + same.sumOf { it.observations },
            )
        }
        return remaining + merged
    }

    fun storeyFor(storeys: List<Storey>, y: Float): String? =
        storeys.lastOrNull { it.floorY <= y + 0.3f }?.id ?: storeys.firstOrNull()?.id

    private fun mergeRadius(category: String, footprint: Float): Float = when (category) {
        Category.OUTLET, Category.SWITCH -> 0.3f
        Category.DOOR, Category.WINDOW, Category.GATE -> 0.9f
        Category.DUCT -> 0.5f
        Category.STAIRS, Category.BALCONY -> 2.5f
        Category.ROOF, Category.OPEN_SPACE -> 6f
        else -> maxOf(0.5f, 0.6f * footprint)
    }

    private fun labelsAgree(category: String, a: String, b: String): Boolean {
        if (category in setOf(Category.OUTLET, Category.SWITCH, Category.DOOR, Category.WINDOW, Category.GATE,
                Category.STAIRS, Category.BALCONY, Category.ROOF, Category.OPEN_SPACE, Category.DUCT)) return true
        val ta = tokens(a)
        val tb = tokens(b)
        if (ta.isEmpty() || tb.isEmpty()) return true
        // "office chair" and "chair" are the same thing; "chair" and "table" are not.
        return ta.last() == tb.last() || ta.containsAll(tb) || tb.containsAll(ta)
    }

    private fun normalize(label: String) = tokens(label).joinToString(" ")

    private fun tokens(label: String): List<String> =
        label.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.map { singular(it) }

    internal fun singular(word: String): String = when {
        word.length > 4 && word.endsWith("ies") -> word.dropLast(3) + "y"
        word.length > 4 && (word.endsWith("ches") || word.endsWith("shes") || word.endsWith("sses") || word.endsWith("xes")) ->
            word.dropLast(2)
        word.length > 3 && word.endsWith("s") && !word.endsWith("ss") -> word.dropLast(1)
        else -> word
    }

    /**
     * The size to report from several sightings. A box drawn around something seen at an angle is
     * always a bit too big, never too small, so the lower third of the measurements is the best guess.
     */
    private fun typical(values: List<Float>): Float {
        val s = values.sorted()
        return s[(s.size - 1) / 3]
    }
}
