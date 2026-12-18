# Adaptive Orientation — Project Schema v5

## Purpose

Schema v5 adds a second, independently editable layout to each logical scene without replacing the existing scene model used by schema v1-v4 projects.

## Data model

- `SceneProject.layoutMode` is `SINGLE` or `DUAL`.
- Existing `Scene.canvas`, `Scene.backgroundArgb`, and `Scene.elements` remain the primary layout for compatibility.
- `Scene.alternateLayout` stores the opposite orientation's canvas, background, and element list.
- Both variants represent the same logical elements: element IDs and source IDs must match. Geometry, crop, opacity, visibility, locking, z-order, and group membership may differ per variant.
- `Scene.layoutFor(orientation)` resolves the requested variant without silently scaling or substituting the other orientation.
- A DUAL project must provide an alternate layout for every scene.

## Migration

- Schema v1-v3: retain the existing orientation inference and normalization path, then write schema v5.
- Schema v4: preserve the existing normalized single layout and persisted `liveOrientation`; set `layoutMode=SINGLE`; do not invent a second layout.
- Schema v5: require `liveOrientation` and `layoutMode`; encode/decode alternate layouts when present.
- Existing extension IDs, type IDs, source settings, flip transforms, crop, and asset metadata remain persisted.

## Editor workflow

- Scene Editor exposes the primary and alternate orientation as separate editing targets.
- Creating the alternate layout uses a uniform contain-fit transform with centering; it does not stretch or crop existing elements.
- The editor promotes the selected layout into its existing editing commands, then restores the canonical project model before history and autosave.
- Position, size, rotation, crop, opacity, visibility, lock state, and layer ordering are edited on the selected layout only.
- Adding, duplicating, and removing logical elements keeps element/source identity consistent across both layouts.
- Switching scenes returns to that scene's primary orientation if it has no alternate layout.

## Runtime boundary

The editor and persistence foundation do not yet run two encoders simultaneously. The later runtime phase must resolve a complete layout for each output orientation, create independent compositor/encoder pipelines, share audio/capture only where safe, run resource preflight, and report partial output failure independently.

Two RTMP ingests alone do not provide per-viewer adaptive playback. Platform-native adaptive renditions or an OSS-compatible distribution server/player are still required for automatic viewer-side selection.

## Acceptance criteria

- Schema v1-v4 projects remain readable.
- Schema v4 geometry and orientation survive v5 migration unchanged.
- Schema v5 round-trips both independent layouts exactly.
- DUAL projects cannot be saved without a complete alternate layout per scene.
- Layout variants cannot silently reference different logical source elements.
- Scene Editor can switch between available variants and edit them without overwriting the other variant.
- Structural element changes preserve logical identity in both variants.
- Layer order can be changed independently per orientation.
