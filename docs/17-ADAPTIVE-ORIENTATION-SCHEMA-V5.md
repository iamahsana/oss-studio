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

## Runtime boundary

This change is persistence/model foundation only. It does not claim that the editor exposes variant switching or that two encoders run simultaneously. The later runtime phase must resolve a complete layout for each output orientation, run resource preflight, and report partial output failure independently.

Two RTMP ingests alone do not provide per-viewer adaptive playback. Platform-native adaptive renditions or an OSS-compatible distribution server/player are still required for automatic viewer-side selection.

## Acceptance criteria

- Schema v1-v4 projects remain readable.
- Schema v4 geometry and orientation survive v5 migration unchanged.
- Schema v5 round-trips both independent layouts exactly.
- DUAL projects cannot be saved without a complete alternate layout per scene.
- Layout variants cannot silently reference different logical source elements.
