package com.iamahsana.ossstudio.stream

import com.iamahsana.ossstudio.scene.model.CanvasOrientation
import com.iamahsana.ossstudio.scene.model.Scene
import com.iamahsana.ossstudio.scene.model.SceneLayoutMode
import com.iamahsana.ossstudio.scene.model.SceneProject

/**
 * Immutable, orientation-resolved project snapshots for independent LIVE pipelines.
 *
 * Each pipeline receives a normal SINGLE-layout project. This deliberately keeps
 * the compositor unaware of paired editor variants and prevents it from ever
 * falling back to the wrong orientation when a layout is missing.
 */
data class DualOrientationOutputPlan(
    val portraitProject: SceneProject,
    val landscapeProject: SceneProject
) {
    init {
        require(portraitProject.layoutMode == SceneLayoutMode.SINGLE)
        require(landscapeProject.layoutMode == SceneLayoutMode.SINGLE)
        require(portraitProject.liveOrientation == CanvasOrientation.PORTRAIT)
        require(landscapeProject.liveOrientation == CanvasOrientation.LANDSCAPE)
        require(portraitProject.id == landscapeProject.id)
        require(portraitProject.scenes.map { it.id } == landscapeProject.scenes.map { it.id })
        require(portraitProject.scenes.all { it.alternateLayout == null })
        require(landscapeProject.scenes.all { it.alternateLayout == null })
    }

    companion object {
        /**
         * Resolve both variants before acquiring encoders or starting capture.
         * Throws when the project is not explicitly configured for complete DUAL output.
         */
        fun create(project: SceneProject): DualOrientationOutputPlan {
            require(project.layoutMode == SceneLayoutMode.DUAL) {
                "Project must enable DUAL layout mode before dual LIVE output"
            }
            require(project.scenes.isNotEmpty()) { "Project has no scenes" }
            require(project.scenes.all { it.alternateLayout != null }) {
                "Every scene must have both orientation layouts before dual LIVE output"
            }
            return DualOrientationOutputPlan(
                portraitProject = resolve(project, CanvasOrientation.PORTRAIT),
                landscapeProject = resolve(project, CanvasOrientation.LANDSCAPE)
            )
        }

        private fun resolve(
            project: SceneProject,
            orientation: CanvasOrientation
        ): SceneProject {
            val resolvedScenes = project.scenes.map { scene ->
                val layout = scene.layoutFor(orientation)
                    ?: throw IllegalArgumentException(
                        "Scene ${scene.name} has no ${orientation.name} layout"
                    )
                scene.copy(
                    canvas = layout.canvas,
                    backgroundArgb = layout.backgroundArgb,
                    elements = layout.elements,
                    alternateLayout = null
                )
            }
            return project.copy(
                scenes = resolvedScenes,
                liveOrientation = orientation,
                layoutMode = SceneLayoutMode.SINGLE
            )
        }
    }
}
