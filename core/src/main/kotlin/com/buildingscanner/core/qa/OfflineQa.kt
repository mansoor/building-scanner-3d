package com.buildingscanner.core.qa

import com.buildingscanner.core.math.areaText
import com.buildingscanner.core.math.lengthText
import com.buildingscanner.core.model.Area
import com.buildingscanner.core.model.AreaKind
import com.buildingscanner.core.model.Category
import com.buildingscanner.core.model.PlaneKind
import com.buildingscanner.core.model.ScanScene
import com.buildingscanner.core.model.SceneObject
import com.buildingscanner.core.semantics.ObjectMerger

/**
 * An answer to a question about a scan.
 *
 * @param highlightIds ids of the objects or surfaces the answer is about, so the 3D view can point at them
 * @param source "offline" or the name of the AI model that answered
 * @param understood false when the offline engine could not make sense of the question
 */
data class QaAnswer(
    val text: String,
    val highlightIds: List<String> = emptyList(),
    val source: String = "offline",
    val understood: Boolean = true,
)

/**
 * Answers the common questions about a scan without any network: counts, locations, sizes,
 * areas, ceiling heights and lists. It works from the saved scene description only.
 * Free-form questions ("would a piano fit through the front door?") need the AI.
 */
object OfflineQa {
    private val SYNONYMS: Map<String, List<String>> = mapOf(
        Category.DOOR to listOf("door", "doorway", "entrance"),
        Category.WINDOW to listOf("window"),
        Category.OUTLET to listOf("outlet", "plug", "socket", "receptacle", "power point", "wall plug", "plug point"),
        Category.SWITCH to listOf("switch", "light switch", "switchboard"),
        Category.DUCT to listOf("duct", "vent", "air vent", "register", "grille", "exhaust"),
        Category.STAIRS to listOf("stair", "staircase", "step", "stairway"),
        Category.GATE to listOf("gate"),
        Category.BALCONY to listOf("balcony", "terrace", "veranda", "deck"),
        Category.OPEN_SPACE to listOf("backyard", "yard", "garden", "lawn", "patio", "courtyard", "open space", "driveway"),
        Category.ROOF to listOf("roof"),
        Category.FURNITURE to listOf("furniture"),
        Category.FIXTURE to listOf("fixture", "fitting"),
        Category.APPLIANCE to listOf("appliance"),
    )

    private enum class Intent { COUNT, WHERE, HEIGHT, AREA, SIZE, EXISTS, LIST, SUMMARY, UNKNOWN }

    fun answer(scene: ScanScene, question: String): QaAnswer {
        val q = " " + question.lowercase().replace(Regex("[^a-z0-9 ]+"), " ").replace(Regex(" +"), " ").trim() + " "
        val words = q.trim().split(" ").filter { it.isNotEmpty() }.map { ObjectMerger.singular(it) }
        val qs = " " + words.joinToString(" ") + " "

        val area = scene.areas
            .sortedByDescending { it.name.length }
            .firstOrNull { a -> a.name.isNotBlank() && q.contains(" " + a.name.lowercase().trim() + " ") }
        val intent = intentOf(q)
        val inArea = if (area != null) " in ${area.name}" else ""

        val objects = matchObjects(scene, qs, area)

        // Questions about the building as a whole.
        if (intent == Intent.COUNT && objects == null) {
            if (hasAny(qs, "room", "area", "space") && !hasAny(qs, "open space")) {
                val names = scene.areas.joinToString(", ") { it.name }
                return QaAnswer("The scan has ${scene.areas.size} named area${plural(scene.areas.size)}: $names.")
            }
            if (hasAny(qs, "floor", "storey", "story", "level") && !hasAny(qs, "floor area")) {
                return QaAnswer(storeysText(scene))
            }
            if (hasAny(qs, "wall")) {
                val walls = scene.planes.filter { it.kind == PlaneKind.WALL && (area == null || it.areaId == area.id) }
                return QaAnswer(
                    "${walls.size} wall surface${plural(walls.size)} were scanned$inArea, " +
                        "${areaText(walls.sumOf { it.area.toDouble() }.toFloat())} in total.",
                    walls.map { it.id },
                )
            }
        }

        when (intent) {
            Intent.COUNT -> if (objects != null) {
                val (name, list) = objects
                if (list.isEmpty()) return QaAnswer("No $name was found$inArea in this scan.")
                return QaAnswer("There ${be(list.size)} ${list.size} ${nameFor(name, list.size)}$inArea.${breakdown(scene, list, area)}", list.map { it.id })
            }
            Intent.EXISTS -> if (objects != null) {
                val (name, list) = objects
                if (list.isEmpty()) return QaAnswer("No, no $name was found$inArea in this scan.")
                return QaAnswer("Yes, ${list.size} ${nameFor(name, list.size)} ${be(list.size)} in the scan$inArea.${breakdown(scene, list, area)}", list.map { it.id })
            }
            Intent.WHERE -> if (objects != null) {
                val (name, list) = objects
                if (list.isEmpty()) return QaAnswer("No $name was found$inArea in this scan.")
                val lines = list.take(MAX_LINES).joinToString("\n") { "• ${it.label}: ${placeOf(scene, it)}" }
                return QaAnswer(lines + more(list.size), list.map { it.id })
            }
            Intent.HEIGHT -> {
                if (objects != null && objects.second.isNotEmpty() && !hasAny(qs, "ceiling")) {
                    val list = objects.second
                    val lines = list.take(MAX_LINES).joinToString("\n") { "• ${it.label}${areaSuffix(scene, it)}: about ${lengthText(it.size[1])} tall" }
                    return QaAnswer(lines + more(list.size), list.map { it.id })
                }
                val storeys = scene.storeys.filter { it.ceilingHeight != null }
                if (storeys.isNotEmpty()) {
                    val text = storeys.joinToString("\n") { "• Level ${it.index + 1}: ceiling about ${lengthText(it.ceilingHeight!!)} above the floor" }
                    return QaAnswer(text)
                }
                scene.bounds?.let { return QaAnswer("No ceiling was scanned. The scanned part is ${lengthText(it.size[1])} from lowest to highest point.") }
            }
            Intent.AREA -> {
                if (hasAny(qs, "wall")) {
                    val walls = scene.planes.filter { it.kind == PlaneKind.WALL && (area == null || it.areaId == area.id) }
                    return QaAnswer("Wall surface scanned$inArea: ${areaText(walls.sumOf { it.area.toDouble() }.toFloat())}.", walls.map { it.id })
                }
                if (area != null) {
                    val a = scene.stats.areaFloorAreas[area.id]
                    return if (a != null) QaAnswer("${area.name}: about ${areaText(a)} of ${if (area.kind == AreaKind.OUTDOOR) "ground" else "floor"} was scanned.", floorIds(scene, area))
                    else QaAnswer("No floor was captured for ${area.name}, so its area is not known.")
                }
                if (matches(qs, Category.OPEN_SPACE) || hasAny(qs, "outdoor", "outside", "ground")) {
                    return if (scene.stats.groundArea > 0f) QaAnswer("Outdoor ground scanned: about ${areaText(scene.stats.groundArea)}.${areaBreakdown(scene, AreaKind.OUTDOOR)}")
                    else QaAnswer("No outdoor ground was captured in this scan.")
                }
                if (objects != null && objects.second.isNotEmpty() && !hasAny(qs, "floor", "house", "building", "total")) {
                    return sizeAnswer(scene, objects.second)
                }
                val sb = StringBuilder("Floor area scanned: about ${areaText(scene.stats.floorArea)}.")
                if (scene.stats.groundArea > 0f) sb.append(" Outdoor ground: about ${areaText(scene.stats.groundArea)}.")
                sb.append(areaBreakdown(scene, null))
                return QaAnswer(sb.toString(), scene.planes.filter { it.kind == PlaneKind.FLOOR }.map { it.id })
            }
            Intent.SIZE -> {
                if (objects != null && objects.second.isNotEmpty()) return sizeAnswer(scene, objects.second)
                scene.bounds?.let {
                    val s = it.size
                    return QaAnswer("The scanned space spans about ${lengthText(s[0])} by ${lengthText(s[2])}, and ${lengthText(s[1])} from lowest to highest point.")
                }
            }
            Intent.LIST -> {
                if (objects != null) {
                    val (name, list) = objects
                    if (list.isEmpty()) return QaAnswer("No $name was found$inArea in this scan.")
                    return QaAnswer(listText(scene, list), list.map { it.id })
                }
                if (area != null) {
                    val list = scene.objects.filter { it.areaId == area.id }
                    if (list.isEmpty()) return QaAnswer("Nothing has been recognised in ${area.name} yet.")
                    return QaAnswer("In ${area.name}:\n" + listText(scene, list), list.map { it.id })
                }
            }
            Intent.SUMMARY -> return QaAnswer(summary(scene))
            Intent.UNKNOWN -> {}
        }

        return QaAnswer(
            "I can answer counts, locations, sizes, areas and ceiling heights without the internet, for example " +
                "\"How many windows are there?\" or \"Where are the wall plugs?\". " +
                "For other questions, add an Anthropic API key in Settings so Claude can answer from the scan.",
            understood = false,
        )
    }

    /** A plain-language overview of the scan. */
    fun summary(scene: ScanScene): String {
        val sb = StringBuilder()
        sb.append("\"${scene.name}\" has ${scene.areas.size} scanned area${plural(scene.areas.size)}")
        if (scene.areas.isNotEmpty()) sb.append(" (${scene.areas.joinToString(", ") { it.name }})")
        sb.append(". ")
        sb.append(storeysText(scene)).append(' ')
        if (scene.stats.floorArea > 0f) sb.append("Floor area scanned: about ${areaText(scene.stats.floorArea)}. ")
        if (scene.stats.groundArea > 0f) sb.append("Outdoor ground: about ${areaText(scene.stats.groundArea)}. ")
        if (scene.stats.wallCount > 0) sb.append("${scene.stats.wallCount} wall surfaces. ")
        if (scene.objects.isEmpty()) {
            sb.append("Objects have not been recognised yet.")
        } else {
            sb.append("Recognised: ")
            sb.append(scene.stats.objectCounts.entries.joinToString(", ") { "${it.value} ${categoryName(it.key, it.value)}" })
            sb.append('.')
        }
        scene.analysis?.summary?.takeIf { it.isNotBlank() }?.let { sb.append("\n\n").append(it) }
        return sb.toString()
    }

    fun categoryName(category: String, count: Int): String {
        val base = when (category) {
            Category.OUTLET -> "wall plug"
            Category.OPEN_SPACE -> "open space"
            Category.STAIRS -> return if (count == 1) "staircase" else "staircases"
            Category.FURNITURE -> return if (count == 1) "piece of furniture" else "pieces of furniture"
            Category.SWITCH -> return if (count == 1) "switch" else "switches"
            Category.BALCONY -> return if (count == 1) "balcony" else "balconies"
            Category.OTHER -> return if (count == 1) "other item" else "other items"
            else -> category
        }
        return if (count == 1) base else base + "s"
    }

    private fun intentOf(q: String): Intent = when {
        hasAny(q, "how many", "number of", "count") -> Intent.COUNT
        hasAny(q, "where") -> Intent.WHERE
        hasAny(q, "how high", "how tall", "height") -> Intent.HEIGHT
        hasAny(q, "area", "square", "sq ft", "sqft", "how big", "how large") -> Intent.AREA
        hasAny(q, "dimension", "how wide", "how long", "width", "length", "size") -> Intent.SIZE
        hasAny(q, "is there", "are there", "does it have", "do we have", "any ") -> Intent.EXISTS
        hasAny(q, "describe", "summary", "summarize", "summarise", "overview", "tell me about") -> Intent.SUMMARY
        hasAny(q, "list", "what", "which", "show") -> Intent.LIST
        else -> Intent.UNKNOWN
    }

    /** Finds what the question is about. Returns a display name and the matching objects, or null. */
    private fun matchObjects(scene: ScanScene, qs: String, area: Area?): Pair<String, List<SceneObject>>? {
        val pool = scene.objects.filter { area == null || it.areaId == area.id }
        // A specific label ("sofa", "ceiling fan") wins over a whole category.
        val byLabel = scene.objects
            .map { it.label.lowercase().split(Regex("[^a-z0-9]+")).filter { w -> w.isNotEmpty() }.map { w -> ObjectMerger.singular(w) } }
            .filter { it.isNotEmpty() }
            .distinct()
            .sortedByDescending { it.size }
            .firstOrNull { labelWords -> qs.contains(" " + labelWords.joinToString(" ") + " ") }
            ?: scene.objects
                .mapNotNull { it.label.lowercase().split(Regex("[^a-z0-9]+")).lastOrNull { w -> w.isNotEmpty() }?.let { w -> ObjectMerger.singular(w) } }
                .distinct()
                .filter { head -> head.length > 2 && qs.contains(" $head ") && SYNONYMS.values.none { head in it } }
                .map { listOf(it) }
                .firstOrNull()
        if (byLabel != null) {
            val phrase = byLabel.joinToString(" ")
            val list = pool.filter { o ->
                val words = o.label.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.map { ObjectMerger.singular(it) }
                (" " + words.joinToString(" ") + " ").contains(" $phrase ")
            }
            return Pair(phrase, list)
        }
        for ((category, phrases) in SYNONYMS) {
            if (phrases.any { qs.contains(" $it ") }) {
                return Pair(categoryName(category, 1), pool.filter { it.category == category })
            }
        }
        return null
    }

    private fun matches(qs: String, category: String) = SYNONYMS[category]!!.any { qs.contains(" $it ") }

    private fun hasAny(q: String, vararg phrases: String) = phrases.any { q.contains(" ${it.trim()} ") }

    private fun sizeAnswer(scene: ScanScene, list: List<SceneObject>): QaAnswer {
        val lines = list.take(MAX_LINES).joinToString("\n") {
            "• ${it.label}${areaSuffix(scene, it)}: about ${lengthText(it.size[0])} wide, ${lengthText(it.size[1])} tall"
        }
        return QaAnswer(lines + more(list.size), list.map { it.id })
    }

    private fun listText(scene: ScanScene, list: List<SceneObject>): String =
        list.groupBy { it.category }.entries.joinToString("\n") { (category, items) ->
            val names = items.groupingBy { it.label }.eachCount().entries.joinToString(", ") { (label, n) -> if (n > 1) "$label ×$n" else label }
            "• ${categoryName(category, 2).replaceFirstChar { it.uppercase() }} (${items.size}): $names"
        }

    private fun breakdown(scene: ScanScene, list: List<SceneObject>, area: Area?): String {
        if (area != null || scene.areas.size < 2) return ""
        val perArea = list.groupingBy { it.areaId }.eachCount()
        if (perArea.size < 2) return perArea.keys.firstOrNull()?.let { id -> areaName(scene, id)?.let { " All in $it." } } ?: ""
        return " " + perArea.entries.joinToString(", ") { "${areaName(scene, it.key) ?: "Unassigned"}: ${it.value}" } + "."
    }

    private fun areaBreakdown(scene: ScanScene, kind: String?): String {
        val entries = scene.areas.filter { kind == null || it.kind == kind }
            .mapNotNull { a -> scene.stats.areaFloorAreas[a.id]?.let { "${a.name}: ${areaText(it)}" } }
        return if (entries.size < 2) "" else "\n" + entries.joinToString("\n") { "• $it" }
    }

    private fun placeOf(scene: ScanScene, o: SceneObject): String {
        val parts = ArrayList<String>()
        areaName(scene, o.areaId)?.let { parts.add("in $it") }
        val storey = scene.storeys.firstOrNull { it.id == o.storeyId }
        if (storey != null) {
            if (scene.storeys.size > 1) parts.add("level ${storey.index + 1}")
            val above = o.center[1] - storey.floorY
            if (above > 0.05f) parts.add("${lengthText(above)} above the floor")
        }
        return if (parts.isEmpty()) "position recorded in the 3D view" else parts.joinToString(", ")
    }

    private fun floorIds(scene: ScanScene, area: Area) = scene.planes
        .filter { (it.kind == PlaneKind.FLOOR || it.kind == PlaneKind.GROUND) && it.areaId == area.id }.map { it.id }

    private fun storeysText(scene: ScanScene): String = when (scene.storeys.size) {
        0 -> "No floor level was detected."
        1 -> "One level was scanned" + (scene.storeys[0].ceilingHeight?.let { ", with the ceiling about ${lengthText(it)} above the floor." } ?: ".")
        else -> "${scene.storeys.size} levels were scanned."
    }

    private fun areaName(scene: ScanScene, id: String?) = scene.areas.firstOrNull { it.id == id }?.name
    private fun areaSuffix(scene: ScanScene, o: SceneObject) = areaName(scene, o.areaId)?.let { " ($it)" } ?: ""
    private fun nameFor(name: String, count: Int) = if (count == 1 || name.endsWith("s")) name else when {
        name.endsWith("y") && !name.endsWith("ay") && !name.endsWith("ey") -> name.dropLast(1) + "ies"
        name.endsWith("ch") || name.endsWith("sh") || name.endsWith("x") -> name + "es"
        name == "piece of furniture" -> "pieces of furniture"
        else -> name + "s"
    }
    private fun plural(n: Int) = if (n == 1) "" else "s"
    private fun be(n: Int) = if (n == 1) "is" else "are"
    private fun more(total: Int) = if (total > MAX_LINES) "\n…and ${total - MAX_LINES} more." else ""

    private const val MAX_LINES = 12
}
