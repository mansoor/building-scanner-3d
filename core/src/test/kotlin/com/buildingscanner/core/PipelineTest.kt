package com.buildingscanner.core

import com.buildingscanner.core.ai.SceneContext
import com.buildingscanner.core.export.Glb
import com.buildingscanner.core.math.Mat4
import com.buildingscanner.core.math.Vec3
import com.buildingscanner.core.model.Category
import com.buildingscanner.core.model.PlaneKind
import com.buildingscanner.core.model.ScanScene
import com.buildingscanner.core.model.SceneJson
import com.buildingscanner.core.qa.OfflineQa
import com.buildingscanner.core.semantics.ImageRotation
import com.buildingscanner.core.semantics.PlaneClassifier
import com.buildingscanner.core.semantics.PlaneFacing
import com.buildingscanner.core.semantics.SceneBuilder
import com.buildingscanner.core.sim.SampleScan
import com.buildingscanner.core.sim.SyntheticRoom
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Runs the whole pipeline once on the made-up room and checks each stage's result. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PipelineTest {
    private lateinit var tmp: File
    private lateinit var result: SampleScan.Result

    @BeforeAll
    fun build(@TempDir dir: File) {
        tmp = dir
        result = SampleScan.build(File(dir, "scan"))
    }

    private fun near(expected: Float, actual: Float, tolerance: Float, what: String) =
        assertTrue(abs(expected - actual) <= tolerance, "$what: expected about $expected but was $actual")

    @Test
    fun `mesh has the shape and size of the room`() {
        val b = assertNotNull(result.mesh.bounds())
        near(0f, b.min[0], 0.08f, "min x"); near(SyntheticRoom.WIDTH, b.max[0], 0.08f, "max x")
        near(0f, b.min[1], 0.08f, "min y"); near(SyntheticRoom.HEIGHT, b.max[1], 0.08f, "max y")
        near(0f, b.min[2], 0.08f, "min z"); near(SyntheticRoom.DEPTH, b.max[2], 0.08f, "max z")
        // Walls, floor and ceiling are 60.4 m²; the table adds a little and hides a little.
        val area = result.mesh.surfaceArea()
        assertTrue(area in 55f..70f, "surface area was $area")
        assertTrue(result.mesh.triangleCount > 20_000, "too few triangles: ${result.mesh.triangleCount}")
    }

    @Test
    fun `triangles face into the room`() {
        val m = result.mesh
        var up = 0; var down = 0
        for (t in 0 until m.triangleCount) {
            val a = m.indices[t * 3] * 3; val b = m.indices[t * 3 + 1] * 3; val c = m.indices[t * 3 + 2] * 3
            // Only triangles that lie on the floor, away from the table.
            if (m.positions[a + 1] > 0.1f || m.positions[b + 1] > 0.1f || m.positions[c + 1] > 0.1f) continue
            if (m.positions[a] > 1.2f) continue
            val u = Vec3(m.positions[b] - m.positions[a], m.positions[b + 1] - m.positions[a + 1], m.positions[b + 2] - m.positions[a + 2])
            val v = Vec3(m.positions[c] - m.positions[a], m.positions[c + 1] - m.positions[a + 1], m.positions[c + 2] - m.positions[a + 2])
            if (u.cross(v).y > 0f) up++ else down++
        }
        assertTrue(up > 100 && up > down * 20, "floor triangles facing up: $up, down: $down")
    }

    @Test
    fun `floor colour comes from the camera image`() {
        val m = result.mesh
        var n = 0; var r = 0L; var g = 0L; var b = 0L
        for (v in 0 until m.vertexCount) {
            if (m.positions[v * 3 + 1] < 0.06f && m.positions[v * 3] < 1.2f && m.positions[v * 3] > 0.3f && m.positions[v * 3 + 2] in 0.3f..2.7f) {
                r += m.colors[v * 3].toInt() and 0xFF; g += m.colors[v * 3 + 1].toInt() and 0xFF; b += m.colors[v * 3 + 2].toInt() and 0xFF
                n++
            }
        }
        assertTrue(n > 100)
        near(0x96.toFloat(), r.toFloat() / n, 12f, "red"); near(0x6E.toFloat(), g.toFloat() / n, 12f, "green"); near(0x46.toFloat(), b.toFloat() / n, 12f, "blue")
    }

    @Test
    fun `simplifying keeps the shape with fewer triangles`() {
        val simple = result.mesh.simplify(0.12f)
        assertTrue(simple.triangleCount < result.mesh.triangleCount / 3)
        val b = assertNotNull(simple.bounds())
        near(SyntheticRoom.WIDTH, b.max[0] - b.min[0], 0.2f, "width")
        near(result.mesh.surfaceArea(), simple.surfaceArea(), 6f, "area")
    }

    @Test
    fun `surfaces are named and measured`() {
        val s = result.scene
        assertEquals(1, s.storeys.size)
        near(2.6f, assertNotNull(s.storeys[0].ceilingHeight), 0.01f, "ceiling height")
        assertEquals(4, s.planes.count { it.kind == PlaneKind.WALL })
        assertEquals(1, s.planes.count { it.kind == PlaneKind.FLOOR })
        assertEquals(1, s.planes.count { it.kind == PlaneKind.CEILING })
        assertEquals(1, s.planes.count { it.kind == PlaneKind.SURFACE }, "the table top")
        near(12f, s.stats.floorArea, 0.01f, "floor area")
        near(12f, assertNotNull(s.stats.areaFloorAreas["area_1"]), 0.01f, "living room floor area")
        val longWall = s.planes.first { it.kind == PlaneKind.WALL && abs(it.normal[2]) > 0.9f }
        near(4f, longWall.width, 0.01f, "wall length"); near(2.6f, longWall.height, 0.01f, "wall height")
    }

    @Test
    fun `objects are placed in 3D and counted once`() {
        val o = result.scene.objects
        assertEquals(mapOf(Category.DOOR to 1, Category.WINDOW to 1, Category.FIXTURE to 1, Category.OUTLET to 2,
            Category.SWITCH to 1, Category.FURNITURE to 1), result.scene.stats.objectCounts.toMap())
        val window = o.single { it.category == Category.WINDOW }
        assertTrue(Vec3.of(window.center).distanceTo(SyntheticRoom.WINDOW_CENTER) < 0.15f, "window at ${window.center}")
        near(1.2f, window.size[0], 0.2f, "window width"); near(1.0f, window.size[1], 0.2f, "window height")
        assertTrue(window.observations > 1, "seen in several photos")
        assertNotNull(window.normal, "snapped to its wall")
        val door = o.single { it.category == Category.DOOR }
        assertTrue(Vec3.of(door.center).distanceTo(SyntheticRoom.DOOR_CENTER) < 0.2f, "door at ${door.center}")
        val table = o.single { it.category == Category.FURNITURE }
        assertTrue(Vec3.of(table.center).distanceTo(Vec3(2.1f, 0.4f, 1.4f)) < 0.6f, "table at ${table.center}")
    }

    @Test
    fun `GLB file is valid and carries the scene`() {
        val file = File(result.folder, "model.glb")
        val header = ByteBuffer.wrap(file.readBytes().copyOf(20)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x46546C67, header.getInt(0)); assertEquals(2, header.getInt(4))
        assertEquals(file.length().toInt(), header.getInt(8))
        val json = Glb.readJson(file)
        val binLength = json["buffers"]!!.jsonArray[0].jsonObject["byteLength"]!!.jsonPrimitive.int
        assertEquals(file.length().toInt(), 12 + 8 + header.getInt(12) + 8 + binLength)
        val accessors = json["accessors"]!!.jsonArray
        assertEquals(result.mesh.vertexCount, accessors[0].jsonObject["count"]!!.jsonPrimitive.int)
        assertEquals(result.mesh.indices.size, accessors[2].jsonObject["count"]!!.jsonPrimitive.int)
        assertEquals(2 + result.scene.objects.size, json["nodes"]!!.jsonArray.size)
        assertEquals(result.scene, Glb.readScene(file))
        assertEquals(result.scene, SceneJson.decodeFromString(ScanScene.serializer(), File(result.folder, "scene.json").readText()))
    }

    @Test
    fun `scene inside a GLB can be replaced without touching the mesh`() {
        val copy = File(tmp, "copy.glb")
        File(result.folder, "model.glb").copyTo(copy, overwrite = true)
        val fewer = SceneBuilder.withObjects(result.scene, result.scene.objects.take(2), null)
        Glb.updateScene(copy, fewer)
        assertEquals(fewer, Glb.readScene(copy))
        val bytes = copy.readBytes()
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(bytes.size, header.getInt(8))
        val original = File(result.folder, "model.glb").readBytes()
        val binStart = 20 + header.getInt(12)
        val originalBinStart = 20 + ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN).getInt(12)
        assertTrue(bytes.copyOfRange(binStart, bytes.size).contentEquals(original.copyOfRange(originalBinStart, original.size)))
    }

    @Test
    fun `common questions are answered offline`() {
        val s = result.scene
        fun ask(q: String) = OfflineQa.answer(s, q)
        ask("How many wall plugs are there?").let { a -> assertTrue(a.text.contains("2 wall plugs"), a.text) }
        assertEquals(2, ask("how many outlets").highlightIds.size)
        ask("How many doors in the Living room?").let { a -> assertTrue(a.text.contains("is 1 door"), a.text) }
        ask("Where is the window?").let { a -> assertTrue(a.text.contains("Living room"), a.text) }
        ask("What is the floor area?").let { a -> assertTrue(a.text.contains("12.0 m²"), a.text) }
        ask("How big is the living room").let { a -> assertTrue(a.text.contains("12.0 m²"), a.text) }
        ask("How high is the ceiling?").let { a -> assertTrue(a.text.contains("2.60 m"), a.text) }
        ask("Is there a balcony?").let { a -> assertTrue(a.text.startsWith("No"), a.text) }
        ask("is there a table").let { a -> assertTrue(a.text.startsWith("Yes"), a.text) }
        ask("list the furniture").let { a -> assertTrue(a.text.contains("table"), a.text) }
        ask("how many walls").let { a -> assertTrue(a.text.startsWith("4 wall"), a.text) }
        ask("How wide is the door?").let { a -> assertTrue(a.text.contains("wide"), a.text) }
        ask("Describe the building").let { a -> assertTrue(a.text.contains("Sample room"), a.text) }
        assertFalse(ask("Why is the sky blue?").understood)
    }

    @Test
    fun `AI context is compact and complete`() {
        val context = SceneContext.build(result.scene)
        assertTrue(context.length < 12_000, "context is ${context.length} characters")
        for (o in result.scene.objects) assertTrue(context.contains("\"${o.id}\""))
        assertFalse(context.contains("polygon"))
    }

    @Test
    fun `photo rotation maps boxes back to the stored image`() {
        val eye = Vec3(0f, 1.5f, 0f)
        val level = Mat4.cameraPose(eye, Vec3(0f, 1.5f, -1f))
        assertEquals(0, ImageRotation.uprightRotation(level))
        // The same view with the phone turned so the world's "up" lies along the image's right edge.
        val rolledRight = Mat4.cameraPose(eye, Vec3(0f, 1.5f, -1f), up = Vec3(-1f, 0f, 0f))
        assertEquals(270, ImageRotation.uprightRotation(rolledRight))
        val rolledLeft = Mat4.cameraPose(eye, Vec3(0f, 1.5f, -1f), up = Vec3(1f, 0f, 0f))
        assertEquals(90, ImageRotation.uprightRotation(rolledLeft))
        val upsideDown = Mat4.cameraPose(eye, Vec3(0f, 1.5f, -1f), up = Vec3(0f, -1f, 0f))
        assertEquals(180, ImageRotation.uprightRotation(upsideDown))

        // Rotating the stored image 90° clockwise moves its top-left corner to the top-right.
        assertEquals(Pair(0f, 0f), ImageRotation.toStored(1f, 0f, 90))
        assertEquals(Pair(0f, 1f), ImageRotation.toStored(0f, 0f, 90))
        assertEquals(Pair(1f, 0f), ImageRotation.toStored(0f, 0f, 270))
        // The top half of the upright photo is the left half of the stored one.
        assertEquals(listOf(0f, 0.25f, 0.5f, 0.75f), ImageRotation.boxToStored(listOf(0.25f, 0f, 0.75f, 0.5f), 90))
    }

    @Test
    fun `a run of steps is recognised as a staircase`() {
        val planes = ArrayList(SyntheticRoom.rawPlanes("area_1"))
        for (i in 1..6) {
            planes.add(SyntheticRoom.plane(PlaneFacing.UP, Vec3(3.5f, i * 0.18f, 0.3f + i * 0.28f), Vec3.UP, 0.45f, 0.14f, "area_1"))
        }
        val c = PlaneClassifier.classify(planes, result.scene.areas)
        assertEquals(6, c.planes.count { it.kind == PlaneKind.STAIR_STEP })
        val stairs = c.stairs.single()
        assertEquals("6", stairs.attributes["steps_seen"])
        assertEquals("0.18", stairs.attributes["step_rise_m"])
        assertEquals(1, c.planes.count { it.kind == PlaneKind.SURFACE }, "the table is still a table")
    }
}
