package com.iamahsana.ossstudio.scene.persistence

import com.iamahsana.ossstudio.scene.model.CanvasOrientation
import com.iamahsana.ossstudio.scene.model.CanvasSize
import com.iamahsana.ossstudio.scene.model.ElementTransform
import com.iamahsana.ossstudio.scene.model.Scene
import com.iamahsana.ossstudio.scene.model.SceneElement
import com.iamahsana.ossstudio.scene.model.SceneProject
import com.iamahsana.ossstudio.scene.model.SceneSource
import com.iamahsana.ossstudio.scene.model.SceneSourceType
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneProjectJsonCodecMigrationTest {
    @Test
    fun legacySchemaInfersActiveSceneOrientationAndNormalizesAllScenes() {
        val project = sampleProject()
        val legacyJson = JSONObject(SceneProjectJsonCodec.encode(project))
        legacyJson.put("schemaVersion", 3)
        legacyJson.remove("liveOrientation")
        val legacy = legacyJson.toString()

        val decoded = SceneProjectJsonCodec.decodeWithMetadata(legacy)

        assertTrue(decoded.migrated)
        assertEquals(3, decoded.sourceSchemaVersion)
        assertEquals(CanvasOrientation.PORTRAIT, decoded.project.liveOrientation)
        assertTrue(decoded.project.scenes.all { it.canvas == CanvasSize.DEFAULT_PORTRAIT })
        assertEquals(315f, decoded.project.scenes.first { it.id == "active" }.elements.single().transform.y, 0.001f)
        assertEquals("Example text", decoded.project.sources.single().text)
    }

    @Test
    fun schemaV2WithPersistedOrientationTakesPrecedenceOverSceneCanvas() {
        val legacy = JSONObject(SceneProjectJsonCodec.encode(sampleProject()))
            .put("schemaVersion", 2)
            .put("liveOrientation", "LANDSCAPE")
            .toString()

        val decoded = SceneProjectJsonCodec.decodeWithMetadata(legacy)

        assertTrue(decoded.migrated)
        assertEquals(CanvasOrientation.LANDSCAPE, decoded.project.liveOrientation)
        assertTrue(decoded.project.scenes.all { it.canvas == CanvasSize.DEFAULT_LANDSCAPE })
    }

    @Test
    fun schemaV4RoundTripPreservesOrientationAndFlipTransforms() {
        val project = sampleProject().copy(liveOrientation = CanvasOrientation.LANDSCAPE)
        val encoded = SceneProjectJsonCodec.encode(project)
        val decoded = SceneProjectJsonCodec.decodeWithMetadata(encoded)

        assertEquals(4, JSONObject(encoded).getInt("schemaVersion"))
        assertFalse(decoded.migrated)
        assertEquals(project, decoded.project)
    }

    @Test
    fun schemaV4RejectsMissingLiveOrientation() {
        val invalidJson = JSONObject(SceneProjectJsonCodec.encode(sampleProject()))
        invalidJson.remove("liveOrientation")
        val invalid = invalidJson.toString()

        assertTrue(runCatching { SceneProjectJsonCodec.decode(invalid) }.isFailure)
    }

    @Test
    fun rejectsUnsupportedFutureSchema() {
        val future = JSONObject(SceneProjectJsonCodec.encode(sampleProject()))
            .put("schemaVersion", 99)
            .toString()

        assertTrue(runCatching { SceneProjectJsonCodec.decode(future) }.exceptionOrNull() is IllegalArgumentException)
    }

    private fun sampleProject(): SceneProject {
        val projectId = "migration-project"
        val source = SceneSource(id = "text-source", type = SceneSourceType.TEXT, displayName = "Text", text = "Example text")
        val scene = Scene(
            id = "active",
            projectId = projectId,
            name = "Active",
            canvas = CanvasSize(1080, 1350, CanvasOrientation.PORTRAIT),
            elements = listOf(
                SceneElement(
                    id = "element",
                    sourceId = source.id,
                    transform = ElementTransform(
                        x = 10f, y = 30f, width = 240f, height = 120f,
                        rotationDegrees = 12f, flipHorizontal = true, flipVertical = false
                    ),
                    zIndex = 0
                )
            )
        )
        return SceneProject(
            id = projectId,
            name = "Migration project",
            createdAtEpochMillis = 1,
            updatedAtEpochMillis = 2,
            activeSceneId = scene.id,
            scenes = listOf(scene),
            sources = listOf(source)
        )
    }
}
