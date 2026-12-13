# OSS — Product Specification

## Product
Open Stream Software (OSS) is a lightweight, modular Android live-streaming studio. It is designed for creators who need scene composition, media sources, audio control, and multiple streaming destinations from a phone.

## Product principles
1. **LIVE-first:** stability of the live output takes priority over nonessential work.
2. **Performance-first:** memory, CPU/GPU, thermal load, battery, and network use are design constraints from day one.
3. **Modular:** essential capabilities belong in Core; optional capabilities are installed through the Extension Center.
4. **Safe by default:** community extensions are validated, permission-scoped, and unable to control or destabilize Core.
5. **Phone-first:** development, installation, and testing must be practical from an Android phone.

## Initial platform and scope
- Android first; iOS is postponed.
- Target Android 10+ is the current product target; final minSdk is confirmed during compatibility validation.
- Kotlin and Jetpack Compose are the current implementation direction.
- No desktop dependency for normal development/testing workflow.
- Scene preview is explicitly out of the initial release scope. The editor canvas defines the composition sent to LIVE; no duplicate preview renderer is required.
- LIVE supports Portrait (9:16) and Landscape (16:9). Single-orientation mode remains available; the approved Adaptive Orientation direction adds independently editable Portrait and Landscape variants and coordinated dual output. Audience-aware per-viewer selection requires a platform-native capability or a compatible distribution server/player; generic RTMP dual ingest alone does not provide it. See [Adaptive Orientation](16-ADAPTIVE-ORIENTATION.md).

## Main application areas
- **Home:** recent projects, activity, shortcuts, and module information. It is not the LIVE control page.
- **Studio:** streaming destinations, quality, connection state, quick audio controls, LIVE status, and Go Live / End Live.
- **Scene Editor:** canvas whose orientation follows LIVE output settings, elements, layers, asset management, transforms, undo/redo, and scene settings.
- **Audio Mixer:** independent source channels, meters, mute, gain, balance, and LIVE/MONITOR routing.
- **Extension Center:** discover, install, update, inspect, and remove extensions.
- **Settings:** account, appearance, global preferences, storage, backups, module permissions, updates, and diagnostics.

## Scene and source model
A scene is an ordered composition of independently managed sources. The canvas starts empty. Text, image, shape, sticker, emoji, drawing, GIF, video, template, Share Screen, and later camera/USB adapters are elements/sources that users explicitly add. Share Screen is not the canvas and is never attached automatically.

Portrait and Landscape are the only supported LIVE composition orientations: logical 1080×1920 and 1920×1080 respectively. Single-orientation projects remain supported. For Adaptive Orientation, each logical scene may own independently editable Portrait and Landscape variants; a missing variant must be created deliberately and must never be silently stretched or overwritten. Each output uses its matching variant and its own video dimensions. Audience-aware selection is a separate delivery capability and is not implied by sending two RTMP streams. Existing legacy projects migrate as one-variant projects with recovery preservation. Editor viewport rotation, zoom, and pan must never mutate scene geometry. Share Screen remains an ordinary source element that users add explicitly to a scene. See [Adaptive Orientation](16-ADAPTIVE-ORIENTATION.md) for the full model, runtime, delivery, and acceptance requirements.

The Scene Editor is a mandatory PixelLab functional-parity requirement: reproduce PixelLab's editing workflow, screen organization, tool placement, contextual behavior, and complete user-facing feature set as closely as practical. This is not merely a visual inspiration or a reduced canvas editor. The agreed baseline includes a dominant canvas; compact tool rail/shelf; direct object selection, drag, corner resize, rotation handles, crop; text and media editing; contextual typography/style/opacity/shadow/outline/position/size controls where applicable; layer ordering, visibility, lock, duplicate, group, delete; alignment, grid, snapping, guides and safe areas; undo/redo; autosave/recovery; and touch-first, one-handed operation. This list is a minimum baseline, not permission to omit other PixelLab capabilities. The mandatory feature-by-feature acceptance inventory is [PixelLab Feature Parity Matrix](15-PIXELLAB-FEATURE-PARITY.md). Every row must be implemented or receive explicit user-approved deviation before declaring the editor complete. Implement original OSS code and assets and retain OSS branding; do not copy PixelLab proprietary code, assets, or branding.

Every user-addable scene element/source type is delivered as an installable extension, including Text, Image, Shape, Sticker, Emoji, Drawing, GIF, Video, Template, Share Screen, and future camera/source types. These are not permanently bundled as production-installed elements in Core. Core contains the editor interaction tools, extension contracts/registry, scene model, compositor, and runtime interfaces needed to host elements. Element extensions are downloaded only when the user chooses an element that is not installed, and the user is asked before the download begins. Beta/testing builds may bundle the specific element extensions needed for the test so that testers do not have to download them separately.

## Streaming
- Multiple RTMP/RTMPS destinations are required.
- Each destination has independent configuration, state, reconnect behavior, and error reporting.
- Failure of one destination must not terminate other healthy destinations.
- Reuse encoded output only when codec, dimensions, frame rate, and other output constraints are compatible.
- Perform a resource/network preflight before starting multi-destination LIVE.
- Scene changes must not restart the streaming session or encoder unnecessarily.
- LIVE must continue while the user navigates between app pages.

## Audio
The mixer is a dedicated page. Sources may include microphone, capturable per-app playback, combined internal audio fallback, media-source audio, Song Request, USB audio, and future extension sources. Availability depends on Android version, device, permissions, and source-app capture policy.

Each available source has independent controls and routing. LIVE and MONITOR are separate buses. No silent source substitution is allowed. Audio processing must be isolated from video processing so an audio failure cannot stall the video pipeline.

## Accounts and monetization
Guest access supports essential testing and basic use. Authentication is persistent and must not be required again for every debug build. Premium entitlement and payment provider remain implementation decisions. Debug-only developer access must never ship in production. Essential streaming, scene editing, common media sources, Share Screen, and basic mixing are intended to remain available without a subscription.

## Shareable projects
Scene/project packages use the proposed `.osspack` format: a ZIP container with manifest, scene/project data, media assets, thumbnails, version metadata, and license/provenance information. Import must validate archive paths, size, file types, integrity, version compatibility, and conflicts before extracting.

## Non-goals for initial release
- iOS application.
- Live scene preview or duplicate rendering pipeline.
- Arbitrary executable community code without a proven sandbox.
- Guaranteed capture of every Android app's internal audio.
- Unbenchmarked promises about maximum simultaneous GIFs/videos or destinations.
