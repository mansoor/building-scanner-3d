package com.buildingscanner.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The semantic description of one scan. It is saved as `scene.json` next to the mesh
 * and is also embedded in the GLB file (`scenes[0].extras.buildingScan`), so a single
 * GLB carries both the 3D shape and what is in it.
 *
 * All lengths are metres, all positions are in the scan's world frame (+Y up).
 * The format is described for other tools in docs/FORMAT.md.
 */
@Serializable
data class ScanScene(
    val schema: String = SCHEMA,
    val id: String,
    val name: String,
    /** ISO-8601 time the scan was finished. */
    val createdAt: String,
    /** "indoor", "outdoor" or "mixed". */
    val mode: String,
    val units: String = "m",
    val upAxis: String = "Y",
    val voxelSize: Float,
    val device: String = "",
    val appVersion: String = "",
    val areas: List<Area> = emptyList(),
    val storeys: List<Storey> = emptyList(),
    val planes: List<PlaneSurface> = emptyList(),
    val objects: List<SceneObject> = emptyList(),
    val keyframes: List<Keyframe> = emptyList(),
    val mesh: MeshInfo = MeshInfo(),
    val bounds: Bounds? = null,
    val stats: SceneStats = SceneStats(),
    val analysis: Analysis? = null,
    /** How the scan was captured. Absent in scans made before version 0.2. */
    val capture: CaptureInfo? = null,
) {
    companion object {
        const val SCHEMA = "building-scan/1"
    }
}

/** How a scan was captured. It explains a scan that came out badly: too fast, too little usable depth. */
@Serializable
data class CaptureInfo(
    /** "raw" when the phone's unsmoothed depth with a confidence per pixel was used, "smooth" otherwise. */
    val depthSource: String = "",
    /** Depth images that went into the model. */
    val depthFrames: Int = 0,
    /** Depth images left out because the phone was moving too fast for a sharp picture. */
    val skippedFast: Int = 0,
    /** Depth images left out because the camera position at their moment was not known. */
    val skippedUnplaced: Int = 0,
    /** Typical delay in milliseconds between a camera picture and the depth image worked out from it. */
    val depthLagMs: Int = 0,
    /** Share of all depth pixels that were certain enough to use, 0..1. */
    val usableDepth: Float = 0f,
    /** How long the scan took. */
    val durationSeconds: Int = 0,
    /** File holding the depth images the model was built from, if they were kept. */
    val recording: String? = null,
)

/** A named part of the building the person scanned, such as "Kitchen" or "Backyard". */
@Serializable
data class Area(
    val id: String,
    val name: String,
    /** "indoor" or "outdoor". */
    val kind: String = AreaKind.INDOOR,
)

object AreaKind {
    const val INDOOR = "indoor"
    const val OUTDOOR = "outdoor"
}

/** One level of the building, found from the heights of the large floor surfaces. */
@Serializable
data class Storey(
    val id: String,
    /** 0 is the lowest level that was scanned. */
    val index: Int,
    val floorY: Float,
    val ceilingY: Float? = null,
    val ceilingHeight: Float? = null,
    val floorArea: Float = 0f,
)

/** Kinds of flat surface. */
object PlaneKind {
    const val FLOOR = "floor"
    const val GROUND = "ground"
    const val CEILING = "ceiling"
    const val WALL = "wall"
    const val SURFACE = "surface"
    const val STAIR_STEP = "stair_step"
}

/** A flat surface found while scanning: a floor, wall, ceiling, table top and so on. */
@Serializable
data class PlaneSurface(
    val id: String,
    val kind: String,
    val areaId: String? = null,
    val storeyId: String? = null,
    val center: List<Float>,
    val normal: List<Float>,
    /** Outline of the surface as world-space points. */
    val polygon: List<List<Float>>,
    /** Surface area in square metres. */
    val area: Float,
    /** Horizontal extent in metres (for a wall, its length). */
    val width: Float,
    /** For a wall its height; for a horizontal surface its second horizontal extent. */
    val height: Float,
)

/** Categories of things the scan takes note of. */
object Category {
    const val WALL = "wall"
    const val FLOOR = "floor"
    const val CEILING = "ceiling"
    const val ROOF = "roof"
    const val DOOR = "door"
    const val WINDOW = "window"
    const val STAIRS = "stairs"
    const val GATE = "gate"
    const val BALCONY = "balcony"
    const val OPEN_SPACE = "open_space"
    const val FIXTURE = "fixture"
    const val OUTLET = "outlet"
    const val SWITCH = "switch"
    const val DUCT = "duct"
    const val FURNITURE = "furniture"
    const val APPLIANCE = "appliance"
    const val OTHER = "other"

    /** Categories that can be reported as objects (walls, floors and ceilings come from planes). */
    val OBJECT_CATEGORIES = listOf(
        DOOR, WINDOW, STAIRS, GATE, BALCONY, ROOF, OPEN_SPACE, FIXTURE,
        OUTLET, SWITCH, DUCT, FURNITURE, APPLIANCE, OTHER,
    )
}

/** A thing in the building with a position: a door, a wall plug, a sofa, a staircase. */
@Serializable
data class SceneObject(
    val id: String,
    val category: String,
    /** Short name such as "sofa", "double wall plug" or "sliding door". */
    val label: String,
    val areaId: String? = null,
    val storeyId: String? = null,
    val center: List<Float>,
    /** Approximate width, height, depth in metres. */
    val size: List<Float>,
    /** Direction the object faces, when known (for things on a wall this is the wall's normal). */
    val normal: List<Float>? = null,
    val confidence: Float = 1f,
    /** Free-form details such as colour, material, state or count. */
    val attributes: Map<String, String> = emptyMap(),
    /** How many keyframes the object was seen in. */
    val observations: Int = 1,
    /** Ids of the keyframes that show it. */
    val keyframes: List<String> = emptyList(),
    /** "ai" when found in the photos, "geometry" when found from the shape alone. */
    val source: String = "ai",
)

/** A photo kept from the scan, with everything needed to place its pixels in 3D. */
@Serializable
data class Keyframe(
    val id: String,
    /** JPEG file, relative to the scan folder. */
    val file: String,
    /** Raw depth file (little-endian unsigned 16 bit millimetres, row by row), relative to the scan folder. */
    val depthFile: String,
    val width: Int,
    val height: Int,
    val depthWidth: Int,
    val depthHeight: Int,
    /** Pinhole intrinsics at depth-image resolution. */
    val fx: Float,
    val fy: Float,
    val cx: Float,
    val cy: Float,
    /** Camera-to-world transform, column-major 4x4. The camera looks along its local -Z, +Y is up in the image. */
    val pose: List<Float>,
    val areaId: String? = null,
    /** Clockwise rotation in degrees (0, 90, 180, 270) that makes the photo upright. */
    val rotation: Int = 0,
    val timestampMs: Long = 0,
    /**
     * Maps a position in the photo to the same spot in the depth image, both as 0..1 fractions:
     * `u = a*x + b*y + c`, `v = d*x + e*y + f`, stored as [a, b, c, d, e, f].
     * Absent when the two images cover exactly the same view.
     */
    val imageToDepth: List<Float>? = null,
) {
    /** Converts a photo position (fractions) to a depth-image position (fractions). */
    fun photoToDepth(x: Float, y: Float): Pair<Float, Float> {
        val m = imageToDepth ?: return Pair(x, y)
        return Pair(m[0] * x + m[1] * y + m[2], m[3] * x + m[4] * y + m[5])
    }
}

@Serializable
data class MeshInfo(
    val file: String = "model.glb",
    val vertexCount: Int = 0,
    val triangleCount: Int = 0,
)

@Serializable
data class Bounds(val min: List<Float>, val max: List<Float>) {
    val size: List<Float> get() = listOf(max[0] - min[0], max[1] - min[1], max[2] - min[2])
}

/** Numbers worked out from the scan, kept in the file so other tools need no geometry code. */
@Serializable
data class SceneStats(
    /** Indoor floor area in square metres. */
    val floorArea: Float = 0f,
    /** Outdoor ground area in square metres. */
    val groundArea: Float = 0f,
    val wallArea: Float = 0f,
    val wallCount: Int = 0,
    /** Floor or ground area per area id. */
    val areaFloorAreas: Map<String, Float> = emptyMap(),
    /** Number of objects per category. */
    val objectCounts: Map<String, Int> = emptyMap(),
)

/** Record of the AI pass over the keyframes. */
@Serializable
data class Analysis(
    val model: String,
    val analyzedAt: String,
    val keyframesAnalyzed: Int,
    /** A few sentences describing the building. */
    val summary: String = "",
)

val SceneJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}
