# OSS Studio adaptive LIVE prototype test plan

## Prototype boundary

This prototype validates two independent orientation outputs from one logical LIVE project. It does not implement per-viewer adaptive playback. Two RTMP ingest URLs alone cannot make a platform select portrait or landscape automatically for each viewer.

The prototype is not considered device-test-ready until the GPU capture fan-out spike has passed the acceptance checks below and the two independent RTMP sessions are connected to it. The current code is an isolated experiment and must not be enabled from the production LIVE screen.

## Current implementation state

- Scene schema v5 can store independent Portrait and Landscape layouts for each logical scene.
- The output plan can resolve a complete DUAL project into two SINGLE-layout snapshots.
- The lifecycle coordinator and PCM fan-out policy have unit tests.
- Android can statically enumerate compatible AVC encoder candidates. This is not a simultaneous-runtime guarantee.
- `MediaProjectionGpuFanOut` is an experimental EGL/OES implementation. It creates one producer SurfaceTexture/Surface and GPU-blits each captured frame to separate consumer Surfaces with the source timestamp.
- The fan-out class is not connected to MediaProjection, RootEncoder, the audio mixer, or the LIVE UI.
- No device performance, sustained thermal, network, or real RTMP test has passed yet.

## Integration order

1. Prepare two independent RootEncoder output sessions and their independent GL chains.
2. Create one Share Screen `SurfaceFilterRender` input Surface in each GL chain.
3. Wait until both consumer Surfaces are valid and attachable.
4. Start `MediaProjectionGpuFanOut`; wait for its ready callback.
5. Create exactly one MediaProjection VirtualDisplay using the fan-out input Surface and matching capture dimensions.
6. Feed each orientation's own scene compositor into its own encoder; do not share one composed video frame between outputs.
7. Fan out the same timestamped mixed PCM blocks to both audio encoder inputs.
8. Start both RTMP destinations and report connection state separately.
9. On stop, stop both network outputs, detach both consumer filters, release the VirtualDisplay, stop the fan-out worker, then release encoder and audio resources. Cleanup failures must remain retryable.

## Required automated checks

- EGL initialization failure reports a capture failure and leaves no worker or EGL resources.
- Either consumer may fail during attach or frame swap without stopping the healthy consumer.
- Every delivered frame uses the same nondecreasing source timestamp on both outputs.
- Consumer surfaces are queried for their actual dimensions; no fixed output viewport is assumed.
- Detaching one consumer leaves the other receiving frames.
- Detaching the final consumer reports a shared capture failure.
- Stop during initialization, frame delivery, or output failure releases all owned EGL and SurfaceTexture resources.
- A failed output cannot silently be reported as healthy.
- The producer Surface is not released before VirtualDisplay has been released by its owner.

## Real-device acceptance on Realme 13+ 5G

- Confirm the device reports a compatible hardware AVC pair for 720x1280 and 1280x720 at the chosen FPS.
- Start with 720p30 and conservative bitrates; do not begin with 1080p or 60 FPS.
- Run portrait-only and landscape-only baselines, then both simultaneously.
- Verify independent scene placement, text, layer order, and background in each output.
- Verify both outputs contain audible synchronized audio and no repeated, missing, or drifting timestamps.
- Run at least 10 minutes while recording FPS, dropped frames, encoder errors, memory, battery temperature/thermal status, and upload throughput.
- Disconnect one RTMP destination and verify the sibling output remains live.
- Reconnect or stop/restart after a partial failure and verify cleanup completes without requiring an app force-stop.
- Repeat with Share Screen disabled to validate the scene-only path.
- Stop the whole session and verify all projection, EGL, GL, codec, audio, and network resources are released.

## Go/no-go criteria

A prototype build may be offered for user testing only after CI passes and the fan-out integration compiles. DUAL LIVE should remain behind an explicit experimental flag until the real-device acceptance checks pass. Any encoder, EGL, thermal, memory, or uplink uncertainty must result in a clear preflight warning and a single-orientation fallback.

A passing emulator smoke test is necessary but not sufficient. Realme sustained dual-encoder behavior and actual RTMP playback are the final gate for the first field trial.
