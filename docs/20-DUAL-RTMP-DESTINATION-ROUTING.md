# DUAL LIVE RTMP destination routing

## Profile roles

RTMP destination profiles now carry a non-secret routing role:

- `GENERAL`: legacy/default profile; participates in SINGLE output fan-out.
- `PORTRAIT`: explicit DUAL LIVE portrait destination.
- `LANDSCAPE`: explicit DUAL LIVE landscape destination.

The encrypted profile vault stores the role alongside each profile. Existing vault entries without a role are read as `GENERAL`, so upgrading does not require resetting or re-entering stream keys.

## Validation contract

DUAL output must resolve exactly one enabled profile for each orientation. Duplicate assignments, missing assignments, disabled profiles, or reuse of one profile for both orientations fail validation before any encoder starts. GENERAL profiles are ignored in DUAL mode.

SINGLE output behavior remains unchanged: all enabled profiles continue to receive the same encoded composition through the existing multi-destination pipeline, regardless of their saved DUAL role.

## Current implementation boundary

The profile editor now allows assigning roles, and `DualRtmpDestinationPlan.resolveAssigned` validates the mapping. This is configuration groundwork only. The production LIVE runtime still uses one compositor/encoder path and has not yet been switched to two orientation-specific RTMP sessions. Do not advertise DUAL LIVE as operational until the two encoder pipelines, shared audio fan-out, capture routing, lifecycle coordination, and partial-failure reporting are integrated and device-tested.
