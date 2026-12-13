# Adaptive Orientation — Dual Composition and Audience-Aware Delivery

Status: approved product direction; implementation design and staged delivery specification.

## Goal

Allow a creator to prepare two independently editable compositions for the same LIVE scene: Portrait (9:16) and Landscape (16:9). OSS must be able to produce both outputs during one LIVE session. When the distribution platform or an OSS-compatible distribution server supports viewport-aware playback, each viewer should receive the matching composition automatically.

This is not a request to rotate or crop one encoded stream for every viewer. The two compositions can have different element positions, sizes, visibility, and overlays.

## User experience

1. In Scene Editor, the creator switches between **Portrait** and **Landscape** variants of the same logical scene.
2. Each variant has its own canvas and independent element transforms, layer order, visibility, and background. Editing one variant must not overwrite the other.
3. Scene identity and scene switching remain shared: switching to logical scene B selects Portrait B for portrait output and Landscape B for landscape output.
4. Studio offers:
   - **Single orientation**: existing one-output behavior.
   - **Dual output**: produce Portrait and Landscape streams simultaneously.
   - **Audience-adaptive delivery**: dual output plus a delivery service/player that selects the matching rendition for each viewer.
5. The user configures destination profiles for each output. The UI clearly reports which destination receives which orientation.
6. If a selected platform does not support simultaneous ingest or viewer-aware rendition selection, OSS must show the exact limitation before LIVE. It must not claim that viewer orientation auto-switching is active.

## Product and model rules

- Supported compositions are exactly Portrait 9:16 (logical 1080×1920) and Landscape 16:9 (logical 1920×1080).
- A project contains logical scenes; each logical scene can have a Portrait variant, a Landscape variant, or both.
- Each variant owns its canvas, background, and element instances/transforms. Shared media assets and source definitions may be referenced by both variants where safe.
- A missing variant is explicit. Do not silently stretch, crop, or destructively convert the other variant at LIVE start. Offer a deliberate create-from-other-orientation action using the existing non-distorting converter, then let the creator adjust it.
- Existing projects with one orientation migrate as a single-variant project. Migration must preserve all scene/source/extension data and keep the original JSON in recovery before atomic replacement.
- Legacy single-orientation projects remain playable in Single orientation mode.
- LIVE orientation and output dimensions are derived from the selected variant, not from device orientation or the creator's phone rotation.
- Portrait and Landscape layouts are independent editor documents; changing the editor viewport must never mutate either layout.
- Existing .osspack import/export must preserve both variants and references to shared assets. Older clients must not silently flatten or discard unknown variants.

## Streaming architecture

- One LIVE session owns a coordinated pair of output pipelines when Dual output is enabled.
- Each orientation has its own compositor target and video encoder configuration because width/height and scene geometry differ. Do not send the same encoded H.264 video packets to both orientations.
- Source capture and audio capture should be shared/fanned out where the Android API and source implementation permit it. Do not open duplicate microphone or MediaProjection capture sessions merely to create two outputs.
- Audio must remain continuous and synchronized across both outputs. If separate AAC encoders are required, feed both from one mixer/capture bus.
- Each orientation pipeline may fan its encoded packets to multiple compatible RTMP/RTMPS destinations. Existing per-destination failure isolation must remain intact.
- Failure of one orientation pipeline must not silently stop a healthy other orientation. The session UI must report partial LIVE state and identify the failed output.
- Preflight must estimate encoder count, memory, GPU/CPU, thermal load, bitrate, and aggregate network bandwidth. Dual output must be disabled when the device cannot safely sustain it.
- Start/stop is coordinated: both outputs prepare before LIVE is declared fully active; cleanup releases every encoder/compositor and shared capture exactly once.
- Scene changes must update the corresponding variant in each active compositor without restarting the whole LIVE session.
- Do not promise encoder reuse across portrait and landscape. Encoded audio reuse may be considered only after proving timestamp, codec, and muxer compatibility.

## Delivery semantics and platform boundary

There are three distinct capabilities and the UI must not conflate them:

1. **Dual ingest** — OSS sends two independent streams to two ingest endpoints. This alone does not make a single audience switch automatically.
2. **Platform-native adaptive orientation** — a streaming platform explicitly supports multiple aspect-ratio renditions for one live event and chooses the correct rendition for each viewer. Use only documented, verified platform support.
3. **OSS adaptive distribution** — an OSS-compatible server receives both renditions and serves/selects the appropriate rendition through a player or manifest (for example, an HLS/DASH workflow). This requires a server and viewer player integration; ordinary RTMP ingest alone is insufficient.

For generic RTMP/RTMPS destinations, default to honest Dual ingest behavior and show a warning that automatic per-viewer selection is not provided by RTMP itself. Never infer platform capability from a URL or brand name alone; use a maintained capability profile/adapter and require confirmation when capability is unknown.

## UI requirements

- Scene Editor variant switcher: Portrait / Landscape, with a clear missing-variant state and a one-tap Create variant action.
- Studio output panel: separate readiness, resolution, bitrate, destination list, and connection state for each orientation.
- LIVE status: show Portrait LIVE and Landscape LIVE independently; overall state can be Full LIVE, Partial LIVE, or Failed.
- Audience-adaptive status must be separate from encoder status and only show Active after the delivery service confirms it.
- Explain platform restrictions before the user starts. Never label two independent RTMP destinations as viewer-adaptive delivery.
- Keep existing Single orientation mode as the safe default for legacy projects and unsupported devices/platforms.

## Delivery phases

### Phase 1 — data model and migration
- Introduce logical scene identity plus orientation variants.
- Add schema migration and .osspack compatibility tests.
- Preserve legacy single-variant projects and recovery data.
- Add model/editor tests for independent geometry and variant creation.

### Phase 2 — editor workflow
- Add Portrait/Landscape variant switcher.
- Implement create-from-other-variant using non-distorting conversion as a starting point only.
- Verify save/reopen, undo/redo, autosave, missing extension placeholders, and package import/export.

### Phase 3 — dual output runtime
- Introduce coordinated per-orientation compositor/encoder pipelines.
- Share capture/mixer inputs where safe; independently encode video dimensions.
- Add partial-failure handling, teardown safety, resource preflight, and instrumentation.
- Keep Single orientation behavior unchanged.

### Phase 4 — audience-aware delivery integration
- Add a documented capability adapter for a compatible platform or distribution server.
- Verify the same live event exposes both renditions and that viewer playback chooses by viewport.
- Add end-to-end tests using portrait and landscape clients.
- Only then expose the Audience-adaptive delivery: Active state.

## Acceptance criteria

- A creator can build visibly different Portrait and Landscape layouts for one logical scene.
- Saving/reopening the project preserves both layouts without geometry loss.
- Switching variants never changes the other variant.
- One Go Live action starts both configured outputs when preflight passes.
- Each output reports its own resolution, destination state, bitrate, and errors.
- A failure in one output does not falsely mark the other as failed.
- Stopping LIVE releases both pipelines and shared capture resources without leaks.
- A generic RTMP endpoint is never represented as viewer-aware adaptive delivery unless the platform adapter verifies that behavior.
- A test viewer in portrait and a test viewer in landscape receive the correct rendition through a verified adaptive distribution integration.
- Existing one-orientation projects and existing single-output workflows remain compatible.

## Explicit non-goals

- Automatically rotate one video stream based on the viewer's phone orientation.
- Claim that all social platforms accept two simultaneous streams for one event.
- Assume that two RTMP destinations automatically map to one audience or one live event.
- Duplicate camera, microphone, or screen-capture sessions without a resource and permission review.