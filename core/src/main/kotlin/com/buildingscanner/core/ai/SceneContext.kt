package com.buildingscanner.core.ai

import com.buildingscanner.core.model.ScanScene
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.math.roundToInt

/**
 * A compact version of the scene description for the AI: everything it needs to answer questions
 * (areas, levels, surfaces, objects, measurements) without the bulky outlines and camera data.
 */
object SceneContext {
    fun build(scene: ScanScene): String {
        val areaNames = scene.areas.associate { it.id to it.name }
        return buildJsonObject {
            put("name", scene.name)
            put("mode", scene.mode)
            put("units", "metres; +Y is up; positions are x,y,z")
            scene.bounds?.let { b ->
                put("bounds_min", vec(b.min)); put("bounds_max", vec(b.max)); put("overall_size", vec(b.size))
            }
            putJsonArray("areas") {
                for (a in scene.areas) addJsonObject {
                    put("id", a.id); put("name", a.name); put("kind", a.kind)
                    scene.stats.areaFloorAreas[a.id]?.let { put("floor_area_m2", r(it)) }
                }
            }
            putJsonArray("levels") {
                for (s in scene.storeys) addJsonObject {
                    put("id", s.id); put("number", s.index + 1); put("floor_y", r(s.floorY))
                    s.ceilingHeight?.let { put("ceiling_height_m", r(it)) }
                    put("floor_area_m2", r(s.floorArea))
                }
            }
            putJsonObject("totals") {
                put("indoor_floor_area_m2", r(scene.stats.floorArea))
                put("outdoor_ground_area_m2", r(scene.stats.groundArea))
                put("wall_area_m2", r(scene.stats.wallArea))
                put("wall_count", scene.stats.wallCount)
                putJsonObject("object_counts") { for ((k, v) in scene.stats.objectCounts) put(k, v) }
            }
            putJsonArray("surfaces") {
                for (p in scene.planes) addJsonObject {
                    put("id", p.id); put("kind", p.kind)
                    p.areaId?.let { id -> areaNames[id]?.let { put("area", it) } }
                    p.storeyId?.let { put("level", it) }
                    put("center", vec(p.center)); put("normal", vec(p.normal))
                    put("area_m2", r(p.area)); put("width_m", r(p.width)); put("height_m", r(p.height))
                }
            }
            putJsonArray("objects") {
                for (o in scene.objects) addJsonObject {
                    put("id", o.id); put("category", o.category); put("label", o.label)
                    o.areaId?.let { id -> areaNames[id]?.let { put("area", it) } }
                    o.storeyId?.let { put("level", it) }
                    put("center", vec(o.center)); put("size_w_h_d", vec(o.size))
                    put("confidence", r(o.confidence)); put("times_seen", o.observations)
                    if (o.attributes.isNotEmpty()) putJsonObject("details") { for ((k, v) in o.attributes) put(k, v) }
                    put("found_by", o.source)
                }
            }
            scene.analysis?.summary?.takeIf { it.isNotBlank() }?.let { put("summary", it) }
        }.toString()
    }

    private fun r(v: Float): JsonPrimitive = JsonPrimitive((v * 100f).roundToInt() / 100.0)
    private fun vec(v: List<Float>) = JsonArray(v.map { r(it) })
}
