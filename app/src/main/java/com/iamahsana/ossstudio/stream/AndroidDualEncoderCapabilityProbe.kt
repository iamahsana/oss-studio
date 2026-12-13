package com.iamahsana.ossstudio.stream

import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build

/**
 * Device-side static capability probe for the two AVC encoder configurations.
 *
 * This is deliberately a capability check, not a promise that two encoders can
 * sustain a long LIVE session. Thermal, memory, GPU and uplink headroom still
 * require runtime measurements and a device soak test.
 */
object AndroidDualEncoderCapabilityProbe {
    data class Request(
        val portraitWidth: Int = 720,
        val portraitHeight: Int = 1280,
        val landscapeWidth: Int = 1280,
        val landscapeHeight: Int = 720,
        val fps: Int = 30
    ) {
        init {
            require(portraitWidth > 0 && portraitHeight > 0)
            require(landscapeWidth > 0 && landscapeHeight > 0)
            require(fps in 1..120)
            require(portraitHeight >= portraitWidth)
            require(landscapeWidth >= landscapeHeight)
        }
    }

    data class Candidate(
        val codecName: String,
        val hardwareAccelerated: Boolean,
        val maxSupportedInstances: Int,
        val width: Int,
        val height: Int,
        val fps: Int
    )

    data class Report(
        val portraitCandidates: List<Candidate>,
        val landscapeCandidates: List<Candidate>,
        val selectedPortrait: Candidate?,
        val selectedLandscape: Candidate?,
        val capabilityPairFound: Boolean,
        val runtimeGuarantee: Boolean = false,
        val limitation: String =
            "Codec capability does not guarantee simultaneous sustained encoding; thermal, memory, GPU and uplink checks are still required."
    )

    fun probe(request: Request = Request()): Report {
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { it.isEncoder }
            .flatMap { info ->
                info.supportedTypes
                    .filter { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }
                    .mapNotNull { mime ->
                        val caps = runCatching { info.getCapabilitiesForType(mime) }.getOrNull()
                            ?: return@mapNotNull null
                        val video = caps.videoCapabilities ?: return@mapNotNull null
                        CodecDescriptor(
                            name = info.name,
                            hardware = if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated else !info.isSoftwareOnly,
                            maxInstances = caps.maxSupportedInstances.coerceAtLeast(1),
                            supportsPortrait = runCatching {
                                video.areSizeAndRateSupported(
                                    request.portraitWidth, request.portraitHeight, request.fps.toDouble()
                                )
                            }.getOrDefault(false),
                            supportsLandscape = runCatching {
                                video.areSizeAndRateSupported(
                                    request.landscapeWidth, request.landscapeHeight, request.fps.toDouble()
                                )
                            }.getOrDefault(false)
                        )
                    }
            }

        val portrait = codecs.filter { it.supportsPortrait }.map {
            Candidate(it.name, it.hardware, it.maxInstances, request.portraitWidth, request.portraitHeight, request.fps)
        }.sortedWith(compareByDescending<Candidate> { it.hardwareAccelerated }.thenByDescending { it.maxSupportedInstances })

        val landscape = codecs.filter { it.supportsLandscape }.map {
            Candidate(it.name, it.hardware, it.maxInstances, request.landscapeWidth, request.landscapeHeight, request.fps)
        }.sortedWith(compareByDescending<Candidate> { it.hardwareAccelerated }.thenByDescending { it.maxSupportedInstances })

        val pair = DualEncoderPairSelector.select(portrait, landscape)
        return Report(
            portraitCandidates = portrait,
            landscapeCandidates = landscape,
            selectedPortrait = pair?.first,
            selectedLandscape = pair?.second,
            capabilityPairFound = pair != null
        )
    }

    private data class CodecDescriptor(
        val name: String,
        val hardware: Boolean,
        val maxInstances: Int,
        val supportsPortrait: Boolean,
        val supportsLandscape: Boolean
    )
}

/** Pure selection logic so concurrency assumptions can be unit-tested. */
internal object DualEncoderPairSelector {
    fun select(
        portrait: List<AndroidDualEncoderCapabilityProbe.Candidate>,
        landscape: List<AndroidDualEncoderCapabilityProbe.Candidate>
    ): Pair<AndroidDualEncoderCapabilityProbe.Candidate, AndroidDualEncoderCapabilityProbe.Candidate>? {
        for (p in portrait.filter { it.hardwareAccelerated }) {
            for (l in landscape.filter { it.hardwareAccelerated }) {
                val sameCodecCanRunTwice =
                    p.codecName == l.codecName && p.maxSupportedInstances >= 2
                val distinctCodecs = p.codecName != l.codecName
                if (sameCodecCanRunTwice || distinctCodecs) return p to l
            }
        }
        return null
    }
}
