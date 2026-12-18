package com.iamahsana.ossstudio.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DualEncoderPairSelectorTest {
    private fun candidate(name: String, maxInstances: Int = 1, hardware: Boolean = true, width: Int = 720, height: Int = 1280) =
        AndroidDualEncoderCapabilityProbe.Candidate(
            codecName = name,
            hardwareAccelerated = hardware,
            maxSupportedInstances = maxInstances,
            width = width,
            height = height,
            fps = 30
        )

    @Test
    fun allowsOneCodecOnlyWhenItAdvertisesTwoInstances() {
        val portrait = candidate("codec.shared", maxInstances = 2)
        val landscape = candidate("codec.shared", maxInstances = 2, width = 1280, height = 720)

        val selected = DualEncoderPairSelector.select(listOf(portrait), listOf(landscape))

        assertEquals("codec.shared", selected?.first?.codecName)
        assertEquals("codec.shared", selected?.second?.codecName)
    }

    @Test
    fun allowsTwoDifferentCodecImplementations() {
        val selected = DualEncoderPairSelector.select(
            listOf(candidate("codec.portrait")),
            listOf(candidate("codec.landscape", width = 1280, height = 720))
        )

        assertEquals("codec.portrait", selected?.first?.codecName)
        assertEquals("codec.landscape", selected?.second?.codecName)
    }

    @Test
    fun rejectsOneCodecThatAdvertisesOnlyOneInstance() {
        val portrait = candidate("codec.shared", maxInstances = 1)
        val landscape = candidate("codec.shared", maxInstances = 1, width = 1280, height = 720)

        assertNull(DualEncoderPairSelector.select(listOf(portrait), listOf(landscape)))
    }

    @Test
    fun rejectsSoftwareOnlyPairForDualLive() {
        val portrait = candidate("software.portrait", hardware = false)
        val landscape = candidate("software.landscape", hardware = false, width = 1280, height = 720)

        assertNull(DualEncoderPairSelector.select(listOf(portrait), listOf(landscape)))
    }

    @Test
    fun rejectsMixedHardwareAndSoftwarePair() {
        val portrait = candidate("hardware.portrait", hardware = true)
        val landscape = candidate("software.landscape", hardware = false, width = 1280, height = 720)

        assertNull(DualEncoderPairSelector.select(listOf(portrait), listOf(landscape)))
    }

    @Test
    fun rejectsMissingOrientationCandidates() {
        assertNull(DualEncoderPairSelector.select(emptyList(), listOf(candidate("codec.landscape"))))
        assertNull(DualEncoderPairSelector.select(listOf(candidate("codec.portrait")), emptyList()))
    }
}
