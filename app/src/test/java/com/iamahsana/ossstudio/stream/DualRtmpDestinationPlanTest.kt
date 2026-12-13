package com.iamahsana.ossstudio.stream

import com.iamahsana.ossstudio.stream.rtmp.RtmpDestinationProfile
import com.iamahsana.ossstudio.stream.rtmp.RtmpDestinationRole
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

    @Test
    fun resolvesExactlyOneEnabledProfilePerOrientationRole() {
        val portrait = profile("p").copy(role = RtmpDestinationRole.PORTRAIT)
        val landscape = profile("l").copy(role = RtmpDestinationRole.LANDSCAPE)
        val general = profile("g")
        val plan = DualRtmpDestinationPlan.resolveAssigned(listOf(general, landscape, portrait))
        assertEquals("p", plan.portrait.id)
        assertEquals("l", plan.landscape.id)
    }

    @Test
    fun rejectsAmbiguousOrientationRoleAssignments() {
        val portraitA = profile("p1").copy(role = RtmpDestinationRole.PORTRAIT)
        val portraitB = profile("p2").copy(role = RtmpDestinationRole.PORTRAIT)
        val landscape = profile("l").copy(role = RtmpDestinationRole.LANDSCAPE)
        assertThrows(IllegalArgumentException::class.java) {
            DualRtmpDestinationPlan.resolveAssigned(listOf(portraitA, portraitB, landscape))
        }
    }

    @Test
    fun rejectsMissingOrientationRoleAssignment() {
        val portrait = profile("p").copy(role = RtmpDestinationRole.PORTRAIT)
        assertThrows(IllegalArgumentException::class.java) {
            DualRtmpDestinationPlan.resolveAssigned(listOf(portrait))
        }
    }

}
