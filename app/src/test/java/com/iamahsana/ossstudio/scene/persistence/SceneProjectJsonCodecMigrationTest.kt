package com.iamahsana.ossstudio.scene.persistence

import com.iamahsana.ossstudio.scene.model.CanvasOrientation
import com.iamahsana.ossstudio.scene.model.CanvasSize
import com.iamahsana.ossstudio.scene.model.ElementTransform
import com.iamahsana.ossstudio.scene.model.Scene
import com.iamahsana.ossstudio.scene.model.SceneElement
import com.iamahsana.ossstudio.scene.model.SceneProject
import com.iamahsana.ossstudio.scene.model.SceneLayoutMode
import com.iamahsana.ossstudio.scene.model.SceneLayoutVariant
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
    fun schemaV5RoundTripPreservesOrientationAndFlipTransforms() {
        val project = sampleProject().copy(liveOrientation = CanvasOrientation.LANDSCAPE)
        val encoded = SceneProjectJsonCodec.encode(project)
        val decoded = SceneProjectJsonCodec.decodeWithMetadata(encoded)

        assertEquals(5, JSONObject(encoded).getInt("schemaVersion"))
        assertFalse(decoded.migrated)
        assertEquals(project, decoded.project)
    }

    @Test
    fun schemaV4MigratesToV5WithoutChangingExistingSingleLayout() {
        val scene = sampleProject().scenes.single().copy(canvas = CanvasSize.DEFAULT_LANDSCAPE)
        val project = sampleProject().copy(
            liveOrientation = CanvasOrientation.LANDSCAPE,
            scenes = listOf(scene)
        )
        val legacyJson = JSONObject(SceneProjectJsonCodec.encode(project))
        legacyJson.put("schemaVersion", 4)
        legacyJson.remove("layoutMode")

        val decoded = SceneProjectJsonCodec.decodeWithMetadata(legacyJson.toString())

        assertTrue(decoded.migrated)
        assertEquals(4, decoded.sourceSchemaVersion)
        assertEquals(SceneLayoutMode.SINGLE, decoded.project.layoutMode)
        assertEquals(CanvasOrientation.LANDSCAPE, decoded.project.liveOrientation)
        assertEquals(scene, decoded.project.scenes.single())
    }

    @Test
    fun schemaV5RoundTripPreservesIndependentPortraitAndLandscapeLayouts() {
        val primary = sampleProject().scenes.single()
        val alternateElement = primary.elements.single().copy(
            transform = primary.elements.single().transform.copy(x = 700f, y = 400f),
            zIndex = 1
        )
        val dualScene = primary.copy(
            alternateLayout = SceneLayoutVariant(
                canvas = CanvasSize.DEFAULT_LANDSCAPE,
                backgroundArgb = 0xFF223344,
                elements = listOf(alternateElement)
            )
        )
        val project = sampleProject().copy(
            layoutMode = SceneLayoutMode.DUAL,
            scenes = listOf(dualScene)
        )

        val encoded = SceneProjectJsonCodec.encode(project)
        val decoded = SceneProjectJsonCodec.decode(encoded)

        assertEquals(5, JSONObject(encoded).getInt("schemaVersion"))
        assertEquals(project, decoded)
        assertEquals(10f, decoded.scenes.single().layoutFor(CanvasOrientation.PORTRAIT)!!.elements.single().transform.x, 0.001f)
        assertEquals(700f, decoded.scenes.single().layoutFor(CanvasOrientation.LANDSCAPE)!!.elements.single().transform.x, 0.001f)
    }

    @Test
    fun singleLayoutSceneDoesNotPretendToHaveAnAlternateOrientation() {
        val scene = sampleProject().scenes.single()
        assertEquals(null, scene.layoutFor(CanvasOrientation.LANDSCAPE))
        assertEquals(CanvasOrientation.PORTRAIT, scene.layoutFor(CanvasOrientation.PORTRAIT)?.canvas?.orientation)
    }

    @Test
    fun dualProjectCannotBeCreatedWithoutAlternateLayoutForEveryScene() {
        val project = sampleProject()
        val invalid = runCatching { project.copy(layoutMode = SceneLayoutMode.DUAL) }
        assertTrue(invalid.isFailure)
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
