package com.buildingscanner.core.ai

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.BadRequestException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.Base64ImageSource
import com.anthropic.models.messages.CacheControlEphemeral
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.JsonOutputFormat
import com.anthropic.models.messages.Message
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.buildingscanner.core.model.Category
import com.buildingscanner.core.qa.QaAnswer
import com.buildingscanner.core.semantics.Detection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.Base64

/** A problem talking to the AI, with a message that can be shown to the person as it is. */
class AiException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** One earlier question and its answer, replayed so follow-up questions keep their context. */
class ChatTurn(val question: String, val answer: QaAnswer)

/** A photo sent along with a question. */
class CaptionedImage(val caption: String, val jpeg: ByteArray)

/**
 * The two jobs Claude does for a scan:
 *  1. look at a photo and list the building parts and items in it ([labelPhoto]),
 *  2. answer questions from the scan's description and photos ([ask]).
 *
 * Calls block; run them off the main thread.
 */
class ClaudeScanAi(apiKey: String, private val model: String = DEFAULT_MODEL) : AutoCloseable {
    private val client: AnthropicClient = AnthropicOkHttpClient.builder().apiKey(apiKey).build()

    /**
     * Lists what is visible in one upright JPEG photo.
     * Boxes come back as fractions (0..1) of the photo that was sent.
     */
    fun labelPhoto(jpeg: ByteArray, areaName: String?, outdoor: Boolean): List<Detection> {
        val where = buildString {
            append("This photo is from the ")
            append(if (outdoor) "outside" else "inside")
            append(" of the building")
            if (!areaName.isNullOrBlank()) append(", in the area the person named \"$areaName\"")
            append(". List what you see.")
        }
        val message = send { withFallback ->
            base(withFallback, DETECTION_SCHEMA)
                .system(LABEL_SYSTEM)
                .addUserMessageOfContentBlockParams(listOf(image(jpeg), ContentBlockParam.ofText(where)))
                .build()
        }
        val root = parse(message)
        return root["objects"]!!.jsonArray.mapNotNull { e ->
            val o = e.jsonObject
            val category = o["category"]!!.jsonPrimitive.content
            if (category !in Category.OBJECT_CATEGORIES) return@mapNotNull null
            val x1 = o["x1"]!!.jsonPrimitive.int / 1000f
            val y1 = o["y1"]!!.jsonPrimitive.int / 1000f
            val x2 = o["x2"]!!.jsonPrimitive.int / 1000f
            val y2 = o["y2"]!!.jsonPrimitive.int / 1000f
            val attributes = LinkedHashMap<String, String>()
            for (k in listOf("color", "material", "state", "notes")) {
                o[k]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotEmpty() }?.let { attributes[k] = it }
            }
            Detection(
                category = category,
                label = o["label"]!!.jsonPrimitive.content.trim().lowercase(),
                box = listOf(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2)).map { it.coerceIn(0f, 1f) },
                confidence = o["confidence"]!!.jsonPrimitive.float.coerceIn(0.05f, 0.99f),
                attributes = attributes,
            )
        }
    }

    /** Writes a short description of the building from the scene description (see [SceneContext]). */
    fun describe(sceneContext: String): String {
        val message = send { withFallback ->
            base(withFallback, schema = null)
                .system(DESCRIBE_SYSTEM)
                .addUserMessage("Scan data:\n$sceneContext")
                .build()
        }
        return text(message).trim()
    }

    /**
     * Answers a question about the scan.
     *
     * @param sceneContext the scene description from [SceneContext.build]
     * @param history earlier turns of this conversation, oldest first
     * @param images photos from the scan that may help (already upright)
     */
    fun ask(sceneContext: String, history: List<ChatTurn>, question: String, images: List<CaptionedImage>): QaAnswer {
        val message = send { withFallback ->
            val b = base(withFallback, ANSWER_SCHEMA)
                // The scan data is the same for every question, so it is cached between turns.
                .system("$ASK_SYSTEM\n\nScan data:\n$sceneContext")
                .cacheControl(CacheControlEphemeral.builder().build())
            for (turn in history) {
                b.addUserMessage(turn.question)
                b.addAssistantMessage(buildJsonObject {
                    put("answer", turn.answer.text)
                    putJsonArray("highlight_ids") { turn.answer.highlightIds.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                }.toString())
            }
            val content = ArrayList<ContentBlockParam>()
            for (img in images) {
                content.add(ContentBlockParam.ofText(img.caption))
                content.add(image(img.jpeg))
            }
            content.add(ContentBlockParam.ofText(question))
            b.addUserMessageOfContentBlockParams(content).build()
        }
        val root = parse(message)
        return QaAnswer(
            text = root["answer"]!!.jsonPrimitive.content.trim(),
            highlightIds = root["highlight_ids"]!!.jsonArray.map { it.jsonPrimitive.content },
            source = model,
        )
    }

    override fun close() = client.close()

    private fun base(withFallback: Boolean, schema: JsonOutputFormat.Schema?): MessageCreateParams.Builder {
        val output = OutputConfig.builder().effort(OutputConfig.Effort.MEDIUM)
        if (schema != null) output.format(JsonOutputFormat.builder().schema(schema).build())
        val b = MessageCreateParams.builder()
            .model(model)
            .maxTokens(MAX_TOKENS)
            .outputConfig(output.build())
        if (withFallback) {
            // If a safety filter declines a request, let the API retry it on another model
            // instead of failing the whole scan analysis.
            b.putAdditionalHeader("anthropic-beta", FALLBACK_BETA)
            b.putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
        }
        return b
    }

    private fun send(build: (withFallback: Boolean) -> MessageCreateParams): Message {
        val useFallback = model in MODELS_WITH_FALLBACK
        val message = try {
            try {
                client.messages().create(build(useFallback))
            } catch (e: BadRequestException) {
                // Not every account or platform accepts the fallback option; the request works without it.
                if (!useFallback) throw e
                client.messages().create(build(false))
            }
        } catch (e: UnauthorizedException) {
            throw AiException("The Anthropic API key was not accepted. Check it in Settings.", e)
        } catch (e: PermissionDeniedException) {
            throw AiException("This API key is not allowed to use $model. Pick another model in Settings.", e)
        } catch (e: RateLimitException) {
            throw AiException("The Anthropic API is rate limiting this key. Wait a minute and try again.", e)
        } catch (e: AnthropicServiceException) {
            throw AiException("Claude returned an error (${e.statusCode()}): ${e.message}", e)
        } catch (e: AnthropicIoException) {
            throw AiException("Could not reach Claude. Check the internet connection.", e)
        }
        val stop = message.stopReason().orElse(null)
        if (stop == StopReason.REFUSAL) throw AiException("Claude declined to answer this request.")
        if (stop == StopReason.MAX_TOKENS) throw AiException("Claude's answer was cut off because it was too long.")
        return message
    }

    private fun text(message: Message): String =
        message.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("")

    private fun parse(message: Message): JsonObject = try {
        Json.parseToJsonElement(text(message)).jsonObject
    } catch (e: Exception) {
        throw AiException("Claude's answer could not be read.", e)
    }

    private fun image(jpeg: ByteArray): ContentBlockParam = ContentBlockParam.ofImage(
        Base64ImageSource.builder()
            .mediaType(Base64ImageSource.MediaType.IMAGE_JPEG)
            .data(Base64.getEncoder().encodeToString(jpeg))
            .build(),
    )

    companion object {
        const val DEFAULT_MODEL = "claude-opus-5-5"

        /** Models offered in the app's settings, best first. */
        val MODELS = listOf("claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5")

        private val MODELS_WITH_FALLBACK = setOf("claude-opus-5-5", "claude-sonnet-5-5")
        private const val FALLBACK_BETA = "server-side-fallback-2026-07-01"
        private const val MAX_TOKENS = 16000L

        private val LABEL_SYSTEM = """
            You label photos taken while someone walks through a building with a phone to make a 3D record of it.
            Each photo's findings are later placed in a 3D model using the boxes you give, and merged with
            findings from other photos of the same place, so accuracy of the boxes and consistent naming matter.

            List every distinct item you can see that belongs to one of these categories:
            - door: doors and doorways, including sliding and garage doors
            - window: windows, skylights, glass panels in walls
            - stairs: staircases and steps
            - gate: gates in fences or walls
            - balcony: balconies, terraces, decks
            - roof: the roof of the building, when seen from outside
            - open_space: open outdoor ground such as a backyard, lawn, patio, driveway or courtyard
            - fixture: things built into the building: ceiling lights, lamps fixed to walls, fans, sinks, taps, toilets, showers, bathtubs, built-in cupboards and counters, radiators, smoke detectors, thermostats
            - outlet: wall plugs / power sockets, and data or TV sockets
            - switch: light switches, switch panels, dimmers
            - duct: air ducts, vents, grilles, exhaust openings, air conditioning units
            - furniture: movable furniture such as sofas, chairs, tables, beds, shelves, cabinets, desks
            - appliance: fridges, ovens, washing machines, televisions and similar
            - other: anything else worth recording in an inventory of the building (use sparingly)

            Do not list walls, floors or ceilings; those come from the 3D shape. Do not list people, pets,
            reflections, or things of which only a sliver is visible at the edge of the photo.
            Look carefully for small things on walls: plugs, switches and vents are easy to miss and are wanted.

            For each item give:
            - label: a short lowercase name a person would use ("sofa", "double wall plug", "ceiling light").
              Use the same plain name for the same kind of thing every time.
            - x1, y1, x2, y2: a tight box around the item as whole numbers from 0 to 1000, where (0, 0) is the
              top left of the photo and (1000, 1000) the bottom right.
            - confidence: 0 to 1, how sure you are of the category.
            - color, material, state (for example "open", "closed", "on"), notes: fill in what you can see,
              and leave the others as an empty string.
            If nothing from the list is visible, return an empty list.
        """.trimIndent()

        private val ASK_SYSTEM = """
            You answer questions about one building that was scanned in 3D with a phone. Below is the scan
            data: the named areas, the levels, the flat surfaces (floors, walls, ceilings) with their sizes,
            and the objects that were recognised with their positions and sizes. Photos from the scan may be
            attached to a question.

            Answer from this data and the photos. Give measurements in metres with feet in brackets, and say
            "about" because phone scans are accurate to a few centimetres at best. Work out distances, areas
            and whether things fit from the positions and sizes when asked. If the scan does not contain what
            is needed to answer, say so plainly instead of guessing; parts of the building that were not
            scanned are simply missing from the data. Keep answers short and direct.

            In highlight_ids, list the ids (at most 12) of the objects or surfaces your answer is about, so
            the app can point at them in the 3D view. Use an empty list when the answer is about no
            particular item.
        """.trimIndent()

        private val DESCRIBE_SYSTEM = """
            You are given the data of a 3D scan of a building made with a phone. Write a description of the
            building in three to five plain sentences for its owner: what was scanned, the layout and sizes,
            and the notable things found. Mention only what the data shows. No headings and no lists.
        """.trimIndent()

        private fun prop(type: String) = mapOf("type" to type)

        private val DETECTION_SCHEMA: JsonOutputFormat.Schema = schemaOf(
            properties = mapOf(
                "objects" to mapOf(
                    "type" to "array",
                    "items" to mapOf(
                        "type" to "object",
                        "properties" to mapOf(
                            "category" to mapOf("type" to "string", "enum" to Category.OBJECT_CATEGORIES),
                            "label" to prop("string"),
                            "x1" to prop("integer"), "y1" to prop("integer"),
                            "x2" to prop("integer"), "y2" to prop("integer"),
                            "confidence" to prop("number"),
                            "color" to prop("string"), "material" to prop("string"),
                            "state" to prop("string"), "notes" to prop("string"),
                        ),
                        "required" to listOf(
                            "category", "label", "x1", "y1", "x2", "y2", "confidence", "color", "material", "state", "notes",
                        ),
                        "additionalProperties" to false,
                    ),
                ),
            ),
            required = listOf("objects"),
        )

        private val ANSWER_SCHEMA: JsonOutputFormat.Schema = schemaOf(
            properties = mapOf(
                "answer" to prop("string"),
                "highlight_ids" to mapOf("type" to "array", "items" to prop("string")),
            ),
            required = listOf("answer", "highlight_ids"),
        )

        private fun schemaOf(properties: Map<String, Any>, required: List<String>): JsonOutputFormat.Schema =
            JsonOutputFormat.Schema.builder()
                .putAdditionalProperty("type", JsonValue.from("object"))
                .putAdditionalProperty("properties", JsonValue.from(properties))
                .putAdditionalProperty("required", JsonValue.from(required))
                .putAdditionalProperty("additionalProperties", JsonValue.from(false))
                .build()
    }
}
