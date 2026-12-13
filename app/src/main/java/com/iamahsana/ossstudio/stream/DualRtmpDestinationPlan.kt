package com.iamahsana.ossstudio.stream

import com.iamahsana.ossstudio.stream.rtmp.RtmpDestinationProfile

/**
 * Resolves explicit RTMP routes for the two independent DUAL LIVE encoders.
 *
 * Existing SINGLE mode destination fan-out is intentionally untouched. DUAL
 * mode must never infer orientation from profile order or silently reuse one
 * destination for both encoders.
 */
data class DualRtmpDestinationPlan(
    val portrait: RtmpDestinationProfile,
    val landscape: RtmpDestinationProfile
) {
    init {
        require(portrait.enabled && landscape.enabled) {
            "Both DUAL LIVE destinations must be enabled"
        }
        require(portrait.id != landscape.id) {
            "Portrait and Landscape must use different RTMP destinations"
        }
    }

    companion object {
        /**
         * Resolve the exact profile IDs selected by the user in output settings.
         * Throws a descriptive IllegalArgumentException when a route is missing,
         * disabled, duplicated, or no longer exists.
         */
        fun resolve(
            profiles: List<RtmpDestinationProfile>,
            portraitProfileId: String?,
            landscapeProfileId: String?
        ): DualRtmpDestinationPlan {
            require(!portraitProfileId.isNullOrBlank()) {
                "Select an RTMP destination for Portrait output"
            }
            require(!landscapeProfileId.isNullOrBlank()) {
                "Select an RTMP destination for Landscape output"
            }
            require(portraitProfileId != landscapeProfileId) {
                "Portrait and Landscape must use different RTMP destinations"
            }
            val enabledById = profiles.filter { it.enabled }.associateBy { it.id }
            val portrait = enabledById[portraitProfileId]
                ?: throw IllegalArgumentException("Selected Portrait RTMP destination is missing or disabled")
            val landscape = enabledById[landscapeProfileId]
                ?: throw IllegalArgumentException("Selected Landscape RTMP destination is missing or disabled")
            return DualRtmpDestinationPlan(portrait, landscape)
        }
    }
}
