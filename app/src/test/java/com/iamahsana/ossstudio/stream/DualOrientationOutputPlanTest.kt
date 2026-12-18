package com.iamahsana.ossstudio.stream

import com.iamahsana.ossstudio.scene.model.CanvasOrientation
import com.iamahsana.ossstudio.scene.model.CanvasSize
import com.iamahsana.ossstudio.scene.model.ElementTransform
import com.iamahsana.ossstudio.scene.model.Scene
import com.iamahsana.ossstudio.scene.model.SceneElement
import com.iamahsana.ossstudio.scene.model.SceneLayoutMode
import com.iamahsana.ossstudio.scene.model.SceneLayoutVariant
import com.iamahsana.ossstudio.scene.model.SceneProject
import com.iamahsana.ossstudio.scene.model.SceneSource
import com.iamahsana.ossstudio.scene.model.SceneSourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class DualOrientationOutputPlanTest {
    private fun dualProject(): SceneProject {
        val source = SceneSource(
            id = "title",
            type = SceneSourceType.TEXT,
            displayName = "Title",
            text = "OSS Studio"
        )
        val portraitElement = SceneElement(
            id = "title-element",
            sourceId = source.id,
            transform = ElementTransform(x = 80f, y = 200f, width = 700f, height = 160f),
            zIndex = 0
        )
        val landscapeElement = portraitElement.copy(
            transform = ElementTransform(x = 500f, y = 120f, width = 900f, height = 140f)
        )
        val scene = Scene(
            id = "scene-main",
            projectId = "project-dual",
            name = "Main",
            canvas = CanvasSize.DEFAULT_PORTRAIT,
            backgroundArgb = 0xFF101010,
            elements = listOf(portraitElement),
            alternateLayout = SceneLayoutVariant(
                canvas = CanvasSize.DEFAULT_LANDSCAPE,
                backgroundArgb = 0xFF202020,
                elements = listOf(landscapeElement)
            )
        )
        return SceneProject(
            id = "project-dual",
            name = "Dual project",
            createdAtEpochMillis = 1L,
            updatedAtEpochMillis = 1L,
            activeSceneId = scene.id,
            scenes = listOf(scene),
            sources = listOf(source),
            layoutMode = SceneLayoutMode.DUAL
        )
    }

    @Test
    fun resolvesPortraitAndLandscapeIntoIndependentSingleLayoutProjects() {
        val plan = DualOrientationOutputPlan.create(dualProject())
        val portrait = plan.portraitProject.scenes.single()
        val landscape = plan.landscapeProject.scenes.single()

        assertEquals(CanvasOrientation.PORTRAIT, plan.portraitProject.liveOrientation)
        assertEquals(CanvasOrientation.LANDSCAPE, plan.landscapeProject.liveOrientation)
        assertEquals(SceneLayoutMode.SINGLE, plan.portraitProject.layoutMode)
        assertEquals(SceneLayoutMode.SINGLE, plan.landscapeProject.layoutMode)
        assertEquals(CanvasSize.DEFAULT_PORTRAIT, portrait.canvas)
        assertEquals(CanvasSize.DEFAULT_LANDSCAPE, landscape.canvas)
        assertEquals(80f, portrait.elements.single().transform.x, 0.001f)
        assertEquals(500f, landscape.elements.single().transform.x, 0.001f)
        assertEquals(0xFF101010, portrait.backgroundArgb)
        assertEquals(0xFF202020, landscape.backgroundArgb)
        assertNull(portrait.alternateLayout)
        assertNull(landscape.alternateLayout)
        assertEquals(portrait.id, landscape.id)
        assertEquals(portrait.elements.single().sourceId, landscape.elements.single().sourceId)
    }

    @Test
    fun refusesSingleLayoutProjectsBeforeRuntimePreparation() {
        val project = dualProject().copy(layoutMode = SceneLayoutMode.SINGLE)
        assertThrows(IllegalArgumentException::class.java) {
            DualOrientationOutputPlan.create(project)
        }
    }
}
