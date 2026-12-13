package com.iamahsana.ossstudio.stream

import com.iamahsana.ossstudio.stream.rtmp.RtmpDestinationProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DualRtmpDestinationPlanTest {
    private fun profile(id: String, enabled: Boolean = true) = RtmpDestinationProfile(
        id = id,
        name = "Destination $id",
        serverUrl = "rtmp://example.com/live",
        streamKey = "key-$id",
        enabled = enabled
    )

    @Test
    fun resolvesExplicitPortraitAndLandscapeDestinations() {
        val portrait = profile("portrait")
        val landscape = profile("landscape")
        val plan = DualRtmpDestinationPlan.resolve(
            listOf(landscape, portrait),
            portraitProfileId = "portrait",
            landscapeProfileId = "landscape"
        )
        assertEquals("portrait", plan.portrait.id)
        assertEquals("landscape", plan.landscape.id)
    }

    @Test
    fun rejectsMissingOrientationSelection() {
        assertThrows(IllegalArgumentException::class.java) {
            DualRtmpDestinationPlan.resolve(listOf(profile("a"), profile("b")), "a", null)
        }
    }

    @Test
    fun rejectsSameDestinationForBothOrientations() {
        assertThrows(IllegalArgumentException::class.java) {
            DualRtmpDestinationPlan.resolve(listOf(profile("a")), "a", "a")
        }
    }

    @Test
    fun rejectsDisabledOrRemovedDestination() {
        assertThrows(IllegalArgumentException::class.java) {
            DualRtmpDestinationPlan.resolve(listOf(profile("a"), profile("b", enabled = false)), "a", "b")
        }
    }
}
