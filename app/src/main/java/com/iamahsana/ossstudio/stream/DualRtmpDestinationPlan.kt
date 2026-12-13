package com.iamahsana.ossstudio.stream

import com.iamahsana.ossstudio.stream.rtmp.RtmpDestinationProfile
import com.iamahsana.ossstudio.stream.rtmp.RtmpDestinationRole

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
         * Resolve the two destinations explicitly assigned in the RTMP profile
         * manager. GENERAL profiles are intentionally ignored for DUAL output.
         */
        fun resolveAssigned(profiles: List<RtmpDestinationProfile>): DualRtmpDestinationPlan {
            val enabled = profiles.filter { it.enabled }
            val portrait = enabled.filter { it.role == RtmpDestinationRole.PORTRAIT }
            val landscape = enabled.filter { it.role == RtmpDestinationRole.LANDSCAPE }
            require(portrait.size == 1) {
                "Assign exactly one enabled RTMP destination to Portrait"
            }
            require(landscape.size == 1) {
                "Assign exactly one enabled RTMP destination to Landscape"
            }
            return DualRtmpDestinationPlan(portrait.single(), landscape.single())
        }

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
