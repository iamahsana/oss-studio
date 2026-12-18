package com.iamahsana.ossstudio.scene.model

/**
 * Immutable project mutations used by the editor and persistence layer.
 * Every operation returns a new validated project and advances its update timestamp.
 */
object SceneProjectEditor {
    /**
     * Returns an editor-safe project view with the requested layout promoted into
     * the existing primary scene fields, so all legacy editor operations target it.
     */
    fun projectForOrientation(
        project: SceneProject,
        sceneId: String,
        orientation: CanvasOrientation
    ): SceneProject {
        val scene = project.scenes.firstOrNull { it.id == sceneId }
            ?: throw IllegalArgumentException("Scene does not exist")
        val layout = scene.layoutFor(orientation)
            ?: throw IllegalArgumentException("Requested orientation layout does not exist")
        if (orientation == scene.canvas.orientation) return project
        val originalPrimary = SceneLayoutVariant(
            canvas = scene.canvas,
            backgroundArgb = scene.backgroundArgb,
            elements = scene.elements
        )
        val promoted = scene.copy(
            canvas = layout.canvas,
            backgroundArgb = layout.backgroundArgb,
            elements = layout.elements,
            alternateLayout = originalPrimary
        )
        return project.copy(scenes = project.scenes.map { if (it.id == sceneId) promoted else it })
    }

    /**
     * Restores the canonical primary/alternate slots after editing a promoted view.
     * Project metadata, source changes, and other scene edits are retained.
     */
    fun restoreOrientationEdit(
        originalProject: SceneProject,
        editedProject: SceneProject,
        sceneId: String,
        orientation: CanvasOrientation
    ): SceneProject {
        val originalScene = originalProject.scenes.firstOrNull { it.id == sceneId }
            ?: throw IllegalArgumentException("Original scene does not exist")
        if (orientation == originalScene.canvas.orientation) return editedProject
        require(originalScene.alternateLayout?.canvas?.orientation == orientation) {
            "Requested orientation layout does not exist in the original project"
        }
        val editedScene = editedProject.scenes.firstOrNull { it.id == sceneId }
            ?: throw IllegalArgumentException("Edited scene does not exist")
        val restoredPrimary = editedScene.alternateLayout
            ?: throw IllegalArgumentException("Promoted project lost the original primary layout")
        val restored = editedScene.copy(
            canvas = restoredPrimary.canvas,
            backgroundArgb = restoredPrimary.backgroundArgb,
            elements = restoredPrimary.elements,
            alternateLayout = SceneLayoutVariant(
                canvas = editedScene.canvas,
                backgroundArgb = editedScene.backgroundArgb,
                elements = editedScene.elements
            )
        )
        return editedProject.copy(scenes = editedProject.scenes.map { if (it.id == sceneId) restored else it })
    }

    /**
     * Creates the opposite-orientation layout once, using a uniform contain fit.
     * Existing element IDs, sources, visibility, crop, opacity and layer order are retained.
     */
    fun createAlternateLayout(
        project: SceneProject,
        sceneId: String,
        nowEpochMillis: Long
    ): SceneProject {
        val sceneIndex = project.scenes.indexOfFirst { it.id == sceneId }
        require(sceneIndex >= 0) { "Scene does not exist" }
        val scene = project.scenes[sceneIndex]
        require(scene.alternateLayout == null) { "Alternate layout already exists" }
        val targetCanvas = when (scene.canvas.orientation) {
            CanvasOrientation.PORTRAIT -> CanvasSize.DEFAULT_LANDSCAPE
            CanvasOrientation.LANDSCAPE -> CanvasSize.DEFAULT_PORTRAIT
        }
        val scale = minOf(
            targetCanvas.width.toFloat() / scene.canvas.width,
            targetCanvas.height.toFloat() / scene.canvas.height
        )
        val offsetX = (targetCanvas.width - scene.canvas.width * scale) / 2f
        val offsetY = (targetCanvas.height - scene.canvas.height * scale) / 2f
        val fittedElements = scene.elements.map { element ->
            val transform = element.transform
            element.copy(transform = transform.copy(
                x = transform.x * scale + offsetX,
                y = transform.y * scale + offsetY,
                width = transform.width * scale,
                height = transform.height * scale
            ))
        }
        val alternate = SceneLayoutVariant(
            canvas = targetCanvas,
            backgroundArgb = scene.backgroundArgb,
            elements = fittedElements
        )
        val updatedScene = scene.copy(alternateLayout = alternate)
        return project.copy(
            scenes = project.scenes.toMutableList().also { it[sceneIndex] = updatedScene },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    /** Applies an edit only to the requested orientation; missing variants are never guessed. */
    fun updateLayout(
        project: SceneProject,
        sceneId: String,
        orientation: CanvasOrientation,
        nowEpochMillis: Long,
        transform: (SceneLayoutVariant) -> SceneLayoutVariant
    ): SceneProject {
        val sceneIndex = project.scenes.indexOfFirst { it.id == sceneId }
        require(sceneIndex >= 0) { "Scene does not exist" }
        val scene = project.scenes[sceneIndex]
        val current = scene.layoutFor(orientation)
            ?: throw IllegalArgumentException("Requested orientation layout does not exist")
        val updated = transform(current)
        require(updated.canvas.orientation == orientation) {
            "Layout edits cannot change the selected orientation"
        }
        val updatedScene = scene.withLayout(updated)
        return project.copy(
            scenes = project.scenes.toMutableList().also { it[sceneIndex] = updatedScene },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun setLayoutMode(
        project: SceneProject,
        mode: SceneLayoutMode,
        nowEpochMillis: Long
    ): SceneProject {
        if (mode == SceneLayoutMode.DUAL) {
            require(project.scenes.isNotEmpty() && project.scenes.all { it.alternateLayout != null }) {
                "Create the alternate layout for every scene before enabling dual output"
            }
        }
        return project.copy(
            layoutMode = mode,
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }
    fun addScene(project: SceneProject, scene: Scene, nowEpochMillis: Long): SceneProject {
        require(scene.projectId == project.id) { "Scene belongs to another project" }
        require(project.scenes.none { it.id == scene.id }) { "Scene ID already exists" }
        return project.copy(
            scenes = project.scenes + scene,
            activeSceneId = project.activeSceneId ?: scene.id,
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun removeScene(project: SceneProject, sceneId: String, nowEpochMillis: Long): SceneProject {
        require(project.scenes.any { it.id == sceneId }) { "Scene does not exist" }
        val remaining = project.scenes.filterNot { it.id == sceneId }
        val nextActive = if (project.activeSceneId == sceneId) remaining.firstOrNull()?.id else project.activeSceneId
        return project.copy(
            scenes = remaining,
            activeSceneId = nextActive,
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun addSource(project: SceneProject, source: SceneSource, nowEpochMillis: Long): SceneProject {
        require(project.sources.none { it.id == source.id }) { "Source ID already exists" }
        return project.copy(
            sources = project.sources + source,
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun addAsset(project: SceneProject, asset: SceneAsset, nowEpochMillis: Long): SceneProject {
        require(project.assets.none { it.id == asset.id }) { "Asset ID already exists" }
        require(project.assets.none { it.relativePath == asset.relativePath }) { "Asset path already exists" }
        return project.copy(
            assets = project.assets + asset,
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun updateSceneCanvas(
        project: SceneProject,
        sceneId: String,
        canvas: CanvasSize,
        nowEpochMillis: Long
    ): SceneProject {
        val sceneIndex = project.scenes.indexOfFirst { it.id == sceneId }
        require(sceneIndex >= 0) { "Scene does not exist" }
        return project.copy(
            scenes = project.scenes.toMutableList().also {
                it[sceneIndex] = it[sceneIndex].copy(canvas = canvas)
            },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun updateSource(project: SceneProject, source: SceneSource, nowEpochMillis: Long): SceneProject {
        val sourceIndex = project.sources.indexOfFirst { it.id == source.id }
        require(sourceIndex >= 0) { "Source does not exist" }
        return project.copy(
            sources = project.sources.toMutableList().also { it[sourceIndex] = source },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun duplicateElement(
        project: SceneProject,
        sceneId: String,
        elementId: String,
        nowEpochMillis: Long
    ): SceneProject {
        val sceneIndex = project.scenes.indexOfFirst { it.id == sceneId }
        require(sceneIndex >= 0) { "Scene does not exist" }
        val scene = project.scenes[sceneIndex]
        val original = scene.elements.firstOrNull { it.id == elementId }
            ?: throw IllegalArgumentException("Element does not exist")
        val nextZ = (scene.elements.maxOfOrNull { it.zIndex } ?: -1) + 1
        val transform = original.transform
        val duplicateId = java.util.UUID.randomUUID().toString()
        val duplicate = original.copy(
            id = duplicateId,
            transform = transform.copy(
                x = (transform.x + 24f).coerceAtMost((scene.canvas.width - transform.width).coerceAtLeast(0f)),
                y = (transform.y + 24f).coerceAtMost((scene.canvas.height - transform.height).coerceAtLeast(0f))
            ),
            visible = true,
            locked = false,
            zIndex = nextZ,
            groupId = null
        )
        val alternate = scene.alternateLayout?.let { layout ->
            val alternateOriginal = layout.elements.first { it.id == elementId }
            val alternateTransform = alternateOriginal.transform
            val alternateDuplicate = alternateOriginal.copy(
                id = duplicateId,
                transform = alternateTransform.copy(
                    x = (alternateTransform.x + 24f).coerceAtMost((layout.canvas.width - alternateTransform.width).coerceAtLeast(0f)),
                    y = (alternateTransform.y + 24f).coerceAtMost((layout.canvas.height - alternateTransform.height).coerceAtLeast(0f))
                ),
                visible = true,
                locked = false,
                zIndex = (layout.elements.maxOfOrNull { it.zIndex } ?: -1) + 1,
                groupId = null
            )
            layout.copy(elements = layout.elements + alternateDuplicate)
        }
        return project.copy(
            scenes = project.scenes.toMutableList().also {
                it[sceneIndex] = scene.copy(elements = scene.elements + duplicate, alternateLayout = alternate)
            },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun removeElement(
        project: SceneProject,
        sceneId: String,
        elementId: String,
        nowEpochMillis: Long
    ): SceneProject {
        val sceneIndex = project.scenes.indexOfFirst { it.id == sceneId }
        require(sceneIndex >= 0) { "Scene does not exist" }
        val scene = project.scenes[sceneIndex]
        require(scene.elements.any { it.id == elementId }) { "Element does not exist" }
        val remaining = scene.elements.filterNot { it.id == elementId }
            .sortedBy { it.zIndex }
            .mapIndexed { index, element -> element.copy(zIndex = index) }
        val alternate = scene.alternateLayout?.let { layout ->
            layout.copy(elements = layout.elements.filterNot { it.id == elementId }
                .sortedBy { it.zIndex }
                .mapIndexed { index, element -> element.copy(zIndex = index) })
        }
        return project.copy(
            scenes = project.scenes.toMutableList().also {
                it[sceneIndex] = scene.copy(elements = remaining, alternateLayout = alternate)
            },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun setElementLocked(
        project: SceneProject,
        sceneId: String,
        elementId: String,
        locked: Boolean,
        nowEpochMillis: Long
    ): SceneProject {
        val sceneIndex = project.scenes.indexOfFirst { it.id == sceneId }
        require(sceneIndex >= 0) { "Scene does not exist" }
        val scene = project.scenes[sceneIndex]
        require(scene.elements.any { it.id == elementId }) { "Element does not exist" }
        return project.copy(
            scenes = project.scenes.toMutableList().also { list ->
                list[sceneIndex] = scene.copy(
                    elements = scene.elements.map { if (it.id == elementId) it.copy(locked = locked) else it }
                )
            },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun setElementVisibility(
        project: SceneProject,
        sceneId: String,
        elementId: String,
        visible: Boolean,
        nowEpochMillis: Long
    ): SceneProject {
        val sceneIndex = project.scenes.indexOfFirst { it.id == sceneId }
        require(sceneIndex >= 0) { "Scene does not exist" }
        val scene = project.scenes[sceneIndex]
        require(scene.elements.any { it.id == elementId }) { "Element does not exist" }
        return project.copy(
            scenes = project.scenes.toMutableList().also { list ->
                list[sceneIndex] = scene.copy(
                    elements = scene.elements.map { if (it.id == elementId) it.copy(visible = visible) else it }
                )
            },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun updateElementCrop(
        project: SceneProject,
        sceneId: String,
        elementId: String,
        crop: CropRect,
        nowEpochMillis: Long
    ): SceneProject {
        val sceneIndex = project.scenes.indexOfFirst { it.id == sceneId }
        require(sceneIndex >= 0) { "Scene does not exist" }
        val scene = project.scenes[sceneIndex]
        val target = scene.elements.firstOrNull { it.id == elementId }
            ?: throw IllegalArgumentException("Element does not exist")
        if (target.locked) return project
        return project.copy(
            scenes = project.scenes.toMutableList().also { list ->
                list[sceneIndex] = scene.copy(
                    elements = scene.elements.map { if (it.id == elementId) it.copy(crop = crop) else it }
                )
            },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun setElementOpacity(
        project: SceneProject,
        sceneId: String,
        elementId: String,
        opacity: Float,
        nowEpochMillis: Long
    ): SceneProject {
        require(opacity.isFinite() && opacity in 0f..1f) { "Element opacity must be between 0 and 1" }
        val sceneIndex = project.scenes.indexOfFirst { it.id == sceneId }
        require(sceneIndex >= 0) { "Scene does not exist" }
        val scene = project.scenes[sceneIndex]
        val target = scene.elements.firstOrNull { it.id == elementId }
            ?: throw IllegalArgumentException("Element does not exist")
        if (target.locked) return project
        return project.copy(
            scenes = project.scenes.toMutableList().also { list ->
                list[sceneIndex] = scene.copy(
                    elements = scene.elements.map { if (it.id == elementId) it.copy(opacity = opacity) else it }
                )
            },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun addElement(
        project: SceneProject,
        sceneId: String,
        sourceId: String,
        nowEpochMillis: Long
    ): SceneProject {
        require(project.sources.any { it.id == sourceId }) { "Source does not exist" }
        val sceneIndex = project.scenes.indexOfFirst { it.id == sceneId }
        require(sceneIndex >= 0) { "Scene does not exist" }
        val scene = project.scenes[sceneIndex]
        val nextZ = (scene.elements.maxOfOrNull { it.zIndex } ?: -1) + 1
        val added = SceneElement(sourceId = sourceId, zIndex = nextZ)
        val alternate = scene.alternateLayout?.let { layout ->
            val scale = minOf(
                layout.canvas.width.toFloat() / scene.canvas.width,
                layout.canvas.height.toFloat() / scene.canvas.height
            )
            val offsetX = (layout.canvas.width - scene.canvas.width * scale) / 2f
            val offsetY = (layout.canvas.height - scene.canvas.height * scale) / 2f
            val transform = added.transform
            val mapped = added.copy(
                transform = transform.copy(
                    x = transform.x * scale + offsetX,
                    y = transform.y * scale + offsetY,
                    width = transform.width * scale,
                    height = transform.height * scale
                ),
                zIndex = (layout.elements.maxOfOrNull { it.zIndex } ?: -1) + 1
            )
            layout.copy(elements = layout.elements + mapped)
        }
        val updatedScene = scene.copy(
            elements = scene.elements + added,
            alternateLayout = alternate
        )
        return project.copy(
            scenes = project.scenes.toMutableList().also { it[sceneIndex] = updatedScene },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun moveElement(
        project: SceneProject,
        sceneId: String,
        elementId: String,
        targetIndex: Int,
        nowEpochMillis: Long
    ): SceneProject {
        val sceneIndex = project.scenes.indexOfFirst { it.id == sceneId }
        require(sceneIndex >= 0) { "Scene does not exist" }
        val scene = project.scenes[sceneIndex]
        val ordered = scene.elements.sortedBy { it.zIndex }.toMutableList()
        val fromIndex = ordered.indexOfFirst { it.id == elementId }
        require(fromIndex >= 0) { "Element does not exist" }
        require(targetIndex in ordered.indices) { "Target layer index is out of bounds" }
        val moved = ordered.removeAt(fromIndex)
        ordered.add(targetIndex, moved)
        val normalized = ordered.mapIndexed { index, element -> element.copy(zIndex = index) }
        val alternate = scene.alternateLayout?.let { layout ->
            val alternateOrdered = layout.elements.sortedBy { it.zIndex }.toMutableList()
            val alternateFrom = alternateOrdered.indexOfFirst { it.id == elementId }
            require(alternateFrom >= 0) { "Alternate layout element does not exist" }
            val alternateMoved = alternateOrdered.removeAt(alternateFrom)
            alternateOrdered.add(targetIndex.coerceIn(0, alternateOrdered.size), alternateMoved)
            layout.copy(elements = alternateOrdered.mapIndexed { index, element -> element.copy(zIndex = index) })
        }
        return project.copy(
            scenes = project.scenes.toMutableList().also {
                it[sceneIndex] = scene.copy(elements = normalized, alternateLayout = alternate)
            },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun moveElementInLayout(
        project: SceneProject,
        sceneId: String,
        elementId: String,
        targetIndex: Int,
        orientation: CanvasOrientation,
        nowEpochMillis: Long
    ): SceneProject {
        val sceneIndex = project.scenes.indexOfFirst { it.id == sceneId }
        require(sceneIndex >= 0) { "Scene does not exist" }
        val scene = project.scenes[sceneIndex]
        val layout = scene.layoutFor(orientation)
            ?: throw IllegalArgumentException("Requested orientation layout does not exist")
        val ordered = layout.elements.sortedBy { it.zIndex }.toMutableList()
        val fromIndex = ordered.indexOfFirst { it.id == elementId }
        require(fromIndex >= 0) { "Element does not exist" }
        require(targetIndex in ordered.indices) { "Target layer index is out of bounds" }
        val moved = ordered.removeAt(fromIndex)
        ordered.add(targetIndex, moved)
        val normalized = ordered.mapIndexed { index, element -> element.copy(zIndex = index) }
        val updatedScene = if (orientation == scene.canvas.orientation) {
            scene.copy(elements = normalized)
        } else {
            scene.withLayout(layout.copy(elements = normalized))
        }
        return project.copy(
            scenes = project.scenes.toMutableList().also { it[sceneIndex] = updatedScene },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun updateTransform(
        project: SceneProject,
        sceneId: String,
        elementId: String,
        transform: ElementTransform,
        nowEpochMillis: Long
    ): SceneProject {
        val sceneIndex = project.scenes.indexOfFirst { it.id == sceneId }
        require(sceneIndex >= 0) { "Scene does not exist" }
        val scene = project.scenes[sceneIndex]
        val target = scene.elements.firstOrNull { it.id == elementId }
            ?: throw IllegalArgumentException("Element does not exist")
        if (target.locked) return project
        val updatedScene = scene.copy(
            elements = scene.elements.map {
                if (it.id == elementId) it.copy(transform = transform) else it
            }
        )
        return project.copy(
            scenes = project.scenes.toMutableList().also { it[sceneIndex] = updatedScene },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun groupElements(
        project: SceneProject,
        sceneId: String,
        elementIds: Set<String>,
        nowEpochMillis: Long,
        groupId: String = java.util.UUID.randomUUID().toString()
    ): SceneProject {
        require(elementIds.size >= 2) { "At least two elements are required to create a group" }
        require(groupId.isNotBlank()) { "Group ID must not be blank" }
        val sceneIndex = project.scenes.indexOfFirst { it.id == sceneId }
        require(sceneIndex >= 0) { "Scene does not exist" }
        val scene = project.scenes[sceneIndex]
        require(scene.elements.none { it.groupId == groupId }) {
            "Group ID is already in use in this scene"
        }
        require(scene.elements.count { it.id in elementIds } == elementIds.size) {
            "Every selected element must exist in the scene"
        }
        require(scene.elements.none { it.id in elementIds && it.groupId != null }) {
            "An element already belongs to a group"
        }
        val updatedScene = scene.copy(
            elements = scene.elements.map { element ->
                if (element.id in elementIds) element.copy(groupId = groupId) else element
            }
        )
        return project.copy(
            scenes = project.scenes.toMutableList().also { it[sceneIndex] = updatedScene },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun translateGroup(
        project: SceneProject,
        sceneId: String,
        groupId: String,
        deltaX: Float,
        deltaY: Float,
        nowEpochMillis: Long
    ): SceneProject {
        require(groupId.isNotBlank()) { "Group ID must not be blank" }
        require(deltaX.isFinite() && deltaY.isFinite()) { "Group movement must be finite" }
        val sceneIndex = project.scenes.indexOfFirst { it.id == sceneId }
        require(sceneIndex >= 0) { "Scene does not exist" }
        val scene = project.scenes[sceneIndex]
        val members = scene.elements.filter { it.groupId == groupId }
        require(members.isNotEmpty()) { "Group does not exist" }
        val movable = members.filterNot { it.locked }
        if (movable.isEmpty()) return project
        // Clamp against the visible, rotated footprint rather than the stored
        // unrotated rectangle. This keeps rotated members inside the LIVE canvas.
        val bounds = movable.map { it.transform.rotatedBounds() }
        val minDeltaX = bounds.maxOf { -it.left }
        val maxDeltaX = bounds.minOf { scene.canvas.width - it.right }
        val minDeltaY = bounds.maxOf { -it.top }
        val maxDeltaY = bounds.minOf { scene.canvas.height - it.bottom }
        // A scene may have been resized after its elements were positioned. If a
        // member is larger than the canvas, no shared translation can fit the group.
        if (minDeltaX > maxDeltaX || minDeltaY > maxDeltaY) return project
        val boundedX = deltaX.coerceIn(minDeltaX, maxDeltaX)
        val boundedY = deltaY.coerceIn(minDeltaY, maxDeltaY)
        val updatedScene = scene.copy(
            elements = scene.elements.map { element ->
                if (element.groupId == groupId && !element.locked) {
                    element.copy(transform = element.transform.copy(
                        x = element.transform.x + boundedX,
                        y = element.transform.y + boundedY
                    ))
                } else element
            }
        )
        return project.copy(
            scenes = project.scenes.toMutableList().also { it[sceneIndex] = updatedScene },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun scaleGroup(
        project: SceneProject,
        sceneId: String,
        groupId: String,
        scaleFactor: Float,
        nowEpochMillis: Long
    ): SceneProject {
        require(groupId.isNotBlank()) { "Group ID must not be blank" }
        require(scaleFactor.isFinite() && scaleFactor > 0f) { "Group scale must be positive and finite" }
        val sceneIndex = project.scenes.indexOfFirst { it.id == sceneId }
        require(sceneIndex >= 0) { "Scene does not exist" }
        val scene = project.scenes[sceneIndex]
        val members = scene.elements.filter { it.groupId == groupId }
        require(members.isNotEmpty()) { "Group does not exist" }
        val movable = members.filterNot { it.locked }
        if (movable.isEmpty()) return project
        // Use the group's rotated visual footprint as the scaling frame. Scaling
        // each element around its unrotated top-left causes rotated layers to drift
        // and can push their visible corners outside the LIVE canvas.
        val memberBounds = members.map { it.transform.rotatedBounds() }
        val originX = memberBounds.minOf { it.left }
        val originY = memberBounds.minOf { it.top }
        val right = memberBounds.maxOf { it.right }
        val bottom = memberBounds.maxOf { it.bottom }
        val minScale = movable.maxOf {
            maxOf(16f / it.transform.width, 16f / it.transform.height)
        }
        val maxScaleX = if (right > originX) (scene.canvas.width - originX) / (right - originX) else 2f
        val maxScaleY = if (bottom > originY) (scene.canvas.height - originY) / (bottom - originY) else 2f
        val boundedScale = scaleFactor.coerceIn(
            minScale,
            minOf(maxScaleX, maxScaleY).coerceAtLeast(minScale)
        )
        val updatedScene = scene.copy(
            elements = scene.elements.map { element ->
                if (element.groupId == groupId && !element.locked) {
                    val transform = element.transform
                    val bounds = transform.rotatedBounds()
                    val centerX = (bounds.left + bounds.right) / 2f
                    val centerY = (bounds.top + bounds.bottom) / 2f
                    val scaledWidth = transform.width * boundedScale
                    val scaledHeight = transform.height * boundedScale
                    val scaledCenterX = originX + (centerX - originX) * boundedScale
                    val scaledCenterY = originY + (centerY - originY) * boundedScale
                    element.copy(transform = transform.copy(
                        x = scaledCenterX - scaledWidth / 2f,
                        y = scaledCenterY - scaledHeight / 2f,
                        width = scaledWidth,
                        height = scaledHeight
                    ))
                } else element
            }
        )
        return project.copy(
            scenes = project.scenes.toMutableList().also { it[sceneIndex] = updatedScene },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun ungroupElements(
        project: SceneProject,
        sceneId: String,
        groupId: String,
        nowEpochMillis: Long
    ): SceneProject {
        require(groupId.isNotBlank()) { "Group ID must not be blank" }
        val sceneIndex = project.scenes.indexOfFirst { it.id == sceneId }
        require(sceneIndex >= 0) { "Scene does not exist" }
        val scene = project.scenes[sceneIndex]
        require(scene.elements.any { it.groupId == groupId }) { "Group does not exist" }
        val updatedScene = scene.copy(
            elements = scene.elements.map { element ->
                if (element.groupId == groupId) element.copy(groupId = null) else element
            }
        )
        return project.copy(
            scenes = project.scenes.toMutableList().also { it[sceneIndex] = updatedScene },
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun removeSource(project: SceneProject, sourceId: String, nowEpochMillis: Long): SceneProject {
        require(project.sources.any { it.id == sourceId }) { "Source does not exist" }
        val remainingSources = project.sources.filterNot { it.id == sourceId }
        val removedAssetIds = project.sources
            .filter { it.id == sourceId }
            .mapNotNull { it.assetId }
            .toSet()
        val stillUsedAssetIds = remainingSources.mapNotNull { it.assetId }.toSet()
        val remainingAssets = project.assets.filterNot {
            it.id in removedAssetIds && it.id !in stillUsedAssetIds
        }
        val updatedScenes = project.scenes.map { scene ->
            val remaining = scene.elements.filterNot { it.sourceId == sourceId }
                .sortedBy { it.zIndex }.mapIndexed { index, element -> element.copy(zIndex = index) }
            val alternate = scene.alternateLayout?.let { layout ->
                layout.copy(elements = layout.elements.filterNot { it.sourceId == sourceId }
                    .sortedBy { it.zIndex }.mapIndexed { index, element -> element.copy(zIndex = index) })
            }
            scene.copy(elements = remaining, alternateLayout = alternate)
        }
        return project.copy(
            sources = remainingSources,
            assets = remainingAssets,
            scenes = updatedScenes,
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    fun setActiveScene(project: SceneProject, sceneId: String, nowEpochMillis: Long): SceneProject {
        require(project.scenes.any { it.id == sceneId }) { "Scene does not exist" }
        return project.copy(
            activeSceneId = sceneId,
            updatedAtEpochMillis = nextTimestamp(project, nowEpochMillis)
        )
    }

    private fun nextTimestamp(project: SceneProject, requested: Long): Long {
        require(requested >= 0L) { "Timestamp must not be negative" }
        return maxOf(requested, project.updatedAtEpochMillis)
    }
}
