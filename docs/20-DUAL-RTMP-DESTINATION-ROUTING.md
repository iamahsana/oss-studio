# DUAL LIVE RTMP destination routing

## Profile roles

RTMP destination profiles carry a non-secret routing role:

- `GENERAL`: legacy/default profile; participates in SINGLE output fan-out.
- `PORTRAIT`: explicit DUAL LIVE portrait destination.
- `LANDSCAPE`: explicit DUAL LIVE landscape destination.

The encrypted profile vault stores the role alongside each profile. Existing vault entries without a role are read as `GENERAL`, so upgrading does not require resetting or re-entering stream keys.

## Validation contract

DUAL output must resolve exactly one enabled profile for each orientation. Duplicate assignments, missing assignments, disabled profiles, or reuse of one profile for both orientations fail validation before any encoder starts. GENERAL profiles are ignored in DUAL mode.

SINGLE output behavior remains unchanged: all enabled profiles continue to receive the same encoded composition through the existing multi-destination pipeline, regardless of their saved DUAL role.

## Current runtime prototype

The Android LIVE adapter now contains a first DUAL runtime prototype:

- Creates independent Portrait and Landscape RTMP sessions and GL scene compositors.
- Fans one mixed PCM audio stream out to the prepared orientation encoders.
- Routes each encoder to its explicitly assigned RTMP profile.
- Checks for a compatible hardware AVC encoder pair at the requested output sizes and frame rate before preparing the streams.
- Isolates a failed output so the sibling output can continue, and waits for all compositor attach attempts before reporting screen readiness.
- Rejects Share Screen elements in every scene because the dual MediaProjection/GPU fan-out is not yet connected to this runtime.

The capability probe is a static codec capability check only. It does not guarantee simultaneous sustained encoding, acceptable thermals, sufficient memory/GPU headroom, or adequate uplink bandwidth. The Android emulator CI passing is not a substitute for a physical-device soak test.

## Not yet complete / not yet verified

- Share Screen capture is not supported in this DUAL runtime prototype.
- Per-orientation LIVE status is not yet exposed in the user interface; the current session controller still reports a combined state.
- The two output pipelines have not yet been validated on a physical Android device. Initial device testing should use 720p30 and two assigned RTMP profiles.
- Two RTMP ingest endpoints are not the same as adaptive playback. Generic RTMP does not select an orientation-specific rendition per viewer. Platform-native adaptive playback or an OSS distribution server/player must be implemented separately before claiming per-viewer adaptation.

Treat DUAL LIVE as an experimental prototype until physical-device testing confirms both output paths, audio synchronization, partial-failure behavior, cleanup, and sustained performance.
