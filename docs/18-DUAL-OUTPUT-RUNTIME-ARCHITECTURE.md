# Dual-output LIVE runtime architecture

## Current verified runtime boundary

The Android runtime currently prepares one `RtmpStreamSession` or one `MultiRtmpStreamSession`. MultiStream shares one encoded video output across destinations; it is not a portrait/landscape encoder pair.

Each `RtmpStreamSession` owns a RootEncoder `RtmpStream`, a GL interface, and an encoder configuration. `SceneCanvasLayerController` attaches to one GL interface.

`ShareScreenLayerController` currently creates its own `SurfaceFilterRender` and calls `MediaProjection.createVirtualDisplay(..., targetSurface, ...)`. Therefore, constructing two of these controllers against the same MediaProjection token is not an acceptable dual-output design. Android versions with single-use MediaProjection capture constraints make that especially unsafe.

## Target graph

- One logical LIVE session and one project snapshot.
- Resolve the project into portrait and landscape snapshots before acquiring Android resources.
- Two independent RootEncoder `RtmpStreamSession` instances, each with its own dimensions, bitrate, GL chain, codec state, and RTMP destination.
- Two independent scene compositor chains, one attached to each encoder GL interface.
- One audio capture/mix graph; distribute each timestamped PCM block to both encoder audio inputs through `PcmLiveBlockFanout`.
- When Share Screen is enabled, create exactly one MediaProjection VirtualDisplay. Feed its frames to both compositor chains through a dedicated GPU frame fan-out adapter. Do not create a second VirtualDisplay for the same projection.
- If no Share Screen source is active, each scene compositor can render independently without the capture fan-out adapter.

## RootEncoder integration spike findings

RootEncoder 2.8.1 exposes a second encoder configuration through `prepareVideo(..., recordWidth, recordHeight, recordBitrate)`. However, its documented contract rejects a different record aspect ratio from the stream aspect ratio. That built-in stream-plus-record path therefore cannot directly satisfy simultaneous 9:16 and 16:9 outputs.

Source-level verification against the pinned `2.8.1` tag confirms the limitation:
- `StreamBase` owns one stream `VideoEncoder`, one record `VideoEncoder`, and one `AudioEncoder`. The record encoder's output callback goes to `RecordController.recordVideo`; only the stream encoder callback goes to the protocol-specific `getVideoDataImp` implementation.
- `RtmpStream` owns one `RtmpClient`. The stock class does not route the record encoder's output to a second RTMP client.
- `GlStreamInterface` renders the stream encoder and record encoder surfaces from the same `MainRender` using the same orientation and stream viewport. It does not provide two independently composed scene graphs.
- Multi-preview surfaces are rendered as preview outputs; they are not encoded RTMP renditions.

Therefore, simply activating the built-in record encoder or adding preview surfaces is not a valid implementation of independent portrait and landscape LIVE outputs.

A viable optimization to investigate is a small, pinned RootEncoder fork that:
1. Uses one source/capture and one shared audio encoder/mixer.
2. Renders the two logical scene layouts through separate output-specific GL passes.
3. Feeds two independent video encoder input surfaces with the correct portrait and landscape frame geometry.
4. Exposes the second encoded video output to a second RTMP client, while forwarding the shared AAC packets to both clients.
5. Preserves independent RTMP state, timestamps, keyframe/configuration handling, and teardown for each destination.

This approach may avoid duplicating MediaProjection capture and audio encoding, but it requires a RootEncoder fork and dedicated tests. It is not implemented yet. Before choosing it over two independent stream sessions plus GPU frame fan-out, build a minimal technical spike that proves both aspect ratios, independent overlays, matching timestamps, and failure isolation.

## Capture fan-out requirement

The capture fan-out adapter must:
1. Own one MediaProjection callback, one VirtualDisplay, and one producer surface.
2. Deliver each captured frame to both output GL chains with the same presentation timestamp.
3. Avoid CPU readback and per-frame bitmap copies.
4. Use a tested EGL context/texture-sharing or GPU blit strategy compatible with RootEncoder's GL thread ownership.
5. Retain/release EGL and Surface resources independently and in a deterministic order.
6. Stop both consumers before releasing the producer Surface and VirtualDisplay.

This adapter is a separate implementation task. A second `ShareScreenLayerController` must not be used as a shortcut.

## Partial failure semantics

- Prepare/start/status/stop/release are tracked per orientation.
- A failed encoder or RTMP connection marks only that orientation failed.
- The sibling output remains active unless the user stops the whole LIVE session or a shared dependency (capture/audio) fails.
- A shared audio source failure affects both outputs; a single encoder audio sink failure affects only that output.
- A shared capture producer failure affects both outputs because both depend on the same captured content.
- Teardown retains resource handles when stop/release fails so cleanup can be retried.
- The LIVE UI must show Portrait and Landscape output states separately and distinguish partial LIVE from total failure.

## Resource preflight

Before either encoder is prepared, inspect:
- availability of compatible hardware AVC encoder candidates for both requested dimensions and frame rate (a static Android capability probe now exists);
- advertised maximum concurrent instances when both orientations would use the same codec implementation;
- supported size/rate ranges and encoder capabilities for each requested orientation;
- available memory and a conservative estimate of both GL/compositor pipelines;
- thermal status and sustained-performance headroom;
- configured upload bandwidth versus combined target video/audio bitrates.

Unknown capability data must be shown as unknown, not treated as a pass. If the device cannot prepare both outputs safely, offer a single-orientation fallback before LIVE begins.

## Adaptive playback distinction

Two RTMP outputs are two ingest streams. They do not by themselves make a viewer automatically receive the rendition matching their screen. Per-viewer adaptation still requires a platform-native adaptive-rendition feature or an OSS distribution server/player that selects the appropriate rendition.

## Implemented foundations in this branch

- `DualOrientationOutputPlan`: validates and resolves complete DUAL projects into two independent SINGLE-layout snapshots.
- `DualOutputSessionCoordinator`: unit-testable lifecycle policy with per-output state and failure isolation.
- `PcmLiveBlockFanout`: sends one mixed PCM block to independent encoder sinks and disables only a sink that rejects or throws.
- `AndroidDualEncoderCapabilityProbe`: enumerates AVC encoder capabilities for portrait and landscape sizes and selects a hardware-only candidate pair using codec identity and advertised maximum instance count. A reported maximum is only an upper-bound hint, not a guarantee that both instances can run at once. This is static capability discovery only; it does not prove simultaneous sustained performance or inspect thermal, memory, GPU, or network headroom.
- Unit tests cover project resolution, output lifecycle isolation, PCM fan-out failure isolation, and the pure dual-encoder pair-selection rules.

These are foundations, not a claim that the Android runtime already starts two encoders or shares capture frames. The next Android integration task is to connect the experimental fan-out to two RootEncoder GL chains and one MediaProjection VirtualDisplay, then add EGL instrumentation tests. The static encoder probe must be supplemented with runtime resource checks and real-device sustained tests before DUAL LIVE can be enabled. See `docs/19-ADAPTIVE-LIVE-PROTOTYPE-TEST-PLAN.md` for the acceptance sequence.
