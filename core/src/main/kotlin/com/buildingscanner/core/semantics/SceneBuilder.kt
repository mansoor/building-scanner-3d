package com.buildingscanner.core.semantics

import com.buildingscanner.core.model.Analysis
import com.buildingscanner.core.model.PlaneKind
import com.buildingscanner.core.model.PlaneSurface
import com.buildingscanner.core.model.ScanScene
import com.buildingscanner.core.model.SceneObject
import com.buildingscanner.core.model.SceneStats

/** Puts the numbers of a scan together. */
object SceneBuilder {
    fun stats(planes: List<PlaneSurface>, objects: List<SceneObject>): SceneStats {
        fun total(kind: String) = planes.filter { it.kind == kind }.sumOf { it.area.toDouble() }.toFloat()
        val perArea = planes
            .filter { (it.kind == PlaneKind.FLOOR || it.kind == PlaneKind.GROUND) && it.areaId != null }
            .groupBy { it.areaId!! }
            .mapValues { (_, list) -> list.sumOf { it.area.toDouble() }.toFloat() }
        return SceneStats(
            floorArea = total(PlaneKind.FLOOR),
            groundArea = total(PlaneKind.GROUND),
            wallArea = total(PlaneKind.WALL),
            wallCount = planes.count { it.kind == PlaneKind.WALL },
            areaFloorAreas = perArea,
            objectCounts = objects.groupingBy { it.category }.eachCount().toSortedMap(),
        )
    }

    /** Returns the scene with a new object list (and matching statistics), as after the AI pass. */
    fun withObjects(scene: ScanScene, objects: List<SceneObject>, analysis: Analysis?): ScanScene =
        scene.copy(objects = objects, stats = stats(scene.planes, objects), analysis = analysis ?: scene.analysis)
}
