package com.buildingscanner.app.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import com.buildingscanner.app.data.ChatMessage
import com.buildingscanner.app.data.ScanStore
import com.buildingscanner.app.data.Settings
import com.buildingscanner.core.ai.AiException
import com.buildingscanner.core.ai.CaptionedImage
import com.buildingscanner.core.ai.ChatTurn
import com.buildingscanner.core.ai.ClaudeScanAi
import com.buildingscanner.core.ai.SceneContext
import com.buildingscanner.core.model.Analysis
import com.buildingscanner.core.model.AreaKind
import com.buildingscanner.core.model.Keyframe
import com.buildingscanner.core.model.ScanScene
import com.buildingscanner.core.qa.OfflineQa
import com.buildingscanner.core.semantics.ImageRotation
import com.buildingscanner.core.semantics.Locator
import com.buildingscanner.core.semantics.ObjectMerger
import com.buildingscanner.core.semantics.Observation
import com.buildingscanner.core.semantics.SceneBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Where the search for items in a scan's photos stands. */
data class AnalysisProgress(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val message: String = "",
    val error: String? = null,
)

/**
 * The app's use of Claude: finding items in a scan's photos, and answering questions.
 * Work started here keeps running when the person leaves the screen.
 */
class ScanAi(private val store: ScanStore, private val settings: Settings) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _progress = MutableStateFlow<Map<String, AnalysisProgress>>(emptyMap())

    /** Progress per scan id. */
    val progress: StateFlow<Map<String, AnalysisProgress>> = _progress

    private fun setProgress(id: String, p: AnalysisProgress) = _progress.update { it + (id to p) }

    /** Sends a sample of the scan's photos to Claude, places what it finds in 3D and saves the result. */
    fun analyze(scanId: String) {
        if (_progress.value[scanId]?.running == true) return
        val key = settings.apiKey
        if (key == null) {
            setProgress(scanId, AnalysisProgress(error = "Add an Anthropic API key in Settings first."))
            return
        }
        setProgress(scanId, AnalysisProgress(running = true, message = "Starting…"))
        scope.launch {
            try {
                runAnalysis(scanId, key)
            } catch (e: AiException) {
                setProgress(scanId, AnalysisProgress(error = e.message))
            } catch (e: Exception) {
                setProgress(scanId, AnalysisProgress(error = "The analysis failed: ${e.message ?: e.javaClass.simpleName}"))
            }
        }
    }

    private suspend fun runAnalysis(scanId: String, key: String) {
        val scene = store.load(scanId) ?: throw AiException("The scan could not be opened.")
        val photos = pickEvenly(scene.keyframes, settings.maxPhotos)
        if (photos.isEmpty()) throw AiException("This scan has no photos to look at.")
        val model = settings.model
        val areas = scene.areas.associateBy { it.id }
        val done = AtomicInteger(0)
        val failures = AtomicInteger(0)
        val firstError = AtomicReference<AiException?>(null)
        setProgress(scanId, AnalysisProgress(running = true, total = photos.size, message = "Looking at photos…"))

        ClaudeScanAi(key, model).use { ai ->
            val limit = Semaphore(3)
            val observations = coroutineScope {
                photos.map { kf ->
                    async(Dispatchers.IO) {
                        limit.withPermit {
                            val found = ArrayList<Observation>()
                            try {
                                val jpeg = uprightJpeg(File(store.folder(scanId), kf.file), kf.rotation, 1568)
                                val area = areas[kf.areaId]
                                val detections = ai.labelPhoto(jpeg, area?.name, area?.kind == AreaKind.OUTDOOR)
                                val depth = store.readDepth(scanId, kf)
                                for (d in detections) {
                                    val box = ImageRotation.boxToStored(d.box, kf.rotation)
                                    val located = Locator.locate(kf, depth, box, d.category, scene.planes) ?: continue
                                    found.add(Observation(d, located, kf.id, kf.areaId))
                                }
                            } catch (e: AiException) {
                                failures.incrementAndGet()
                                firstError.compareAndSet(null, e)
                            }
                            setProgress(scanId, AnalysisProgress(running = true, done = done.incrementAndGet(), total = photos.size, message = "Looking at photos…"))
                            found
                        }
                    }
                }.awaitAll().flatten()
            }
            // If no photo could be analysed the cause is the key, the network or the account: report it.
            if (failures.get() == photos.size) throw firstError.get() ?: AiException("Claude could not be reached.")

            setProgress(scanId, AnalysisProgress(running = true, done = photos.size, total = photos.size, message = "Placing items in the 3D model…"))
            val fromGeometry = scene.objects.filter { it.source == "geometry" }
            val objects = ObjectMerger.combineWithGeometry(ObjectMerger.merge(observations, scene.storeys), fromGeometry)
            var updated = SceneBuilder.withObjects(scene, objects, Analysis(model, Instant.now().toString(), photos.size - failures.get()))

            setProgress(scanId, AnalysisProgress(running = true, done = photos.size, total = photos.size, message = "Writing a summary…"))
            val summary = try {
                withContext(Dispatchers.IO) { ai.describe(SceneContext.build(updated)) }
            } catch (e: AiException) {
                ""
            }
            updated = updated.copy(analysis = updated.analysis?.copy(summary = summary))
            store.save(updated)
        }
        val note = if (failures.get() > 0) "${failures.get()} of ${photos.size} photos could not be analysed." else ""
        setProgress(scanId, AnalysisProgress(running = false, done = photos.size, total = photos.size, message = note))
    }

    /**
     * Answers a question about a scan: with Claude when a key is set, otherwise (or when Claude
     * cannot be reached) with the offline engine.
     */
    suspend fun ask(scanId: String, history: List<ChatMessage>, question: String): ChatMessage = withContext(Dispatchers.IO) {
        val scene = store.load(scanId) ?: return@withContext ChatMessage(question, "The scan could not be opened.")
        val offline = OfflineQa.answer(scene, question)
        val key = settings.apiKey
            ?: return@withContext ChatMessage(question, offline.text, offline.highlightIds, "offline")
        try {
            ClaudeScanAi(key, settings.model).use { ai ->
                val turns = history.takeLast(8).map { ChatTurn(it.question, it.toAnswer()) }
                val answer = ai.ask(SceneContext.build(scene), turns, question, photosFor(scene, offline.highlightIds))
                val known = scene.objects.map { it.id }.toSet() + scene.planes.map { it.id }
                ChatMessage(question, answer.text, answer.highlightIds.filter { it in known }, answer.source)
            }
        } catch (e: AiException) {
            ChatMessage(question, offline.text, offline.highlightIds, "offline", note = e.message)
        }
    }

    /** Up to three photos that show the things the question seems to be about. */
    private fun photosFor(scene: ScanScene, ids: List<String>): List<CaptionedImage> {
        val wanted = scene.objects.filter { it.id in ids }.take(3)
        val out = ArrayList<CaptionedImage>()
        val used = HashSet<String>()
        for (o in wanted) {
            val kfId = o.keyframes.firstOrNull { it !in used } ?: continue
            val kf = scene.keyframes.firstOrNull { it.id == kfId } ?: continue
            val file = File(store.folder(scene.id), kf.file)
            if (!file.exists()) continue
            used.add(kfId)
            out.add(CaptionedImage("Photo from the scan showing ${o.label} (${o.id}):", uprightJpeg(file, kf.rotation, 1024)))
        }
        return out
    }

    private fun pickEvenly(keyframes: List<Keyframe>, max: Int): List<Keyframe> {
        if (max <= 0 || keyframes.size <= max) return keyframes
        return List(max) { i -> keyframes[(i.toLong() * keyframes.size / max).toInt()] }
    }

    /** Loads a stored photo, turns it upright and limits its longer side, as JPEG bytes. */
    private fun uprightJpeg(file: File, rotation: Int, maxSide: Int): ByteArray {
        val original = BitmapFactory.decodeFile(file.path) ?: throw AiException("A photo of this scan could not be read.")
        val scale = minOf(1f, maxSide.toFloat() / maxOf(original.width, original.height))
        if (rotation == 0 && scale == 1f) {
            original.recycle()
            return file.readBytes()
        }
        val matrix = Matrix()
        matrix.postScale(scale, scale)
        matrix.postRotate(rotation.toFloat())
        val turned = Bitmap.createBitmap(original, 0, 0, original.width, original.height, matrix, true)
        val out = ByteArrayOutputStream()
        turned.compress(Bitmap.CompressFormat.JPEG, 88, out)
        if (turned !== original) turned.recycle()
        original.recycle()
        return out.toByteArray()
    }
}
