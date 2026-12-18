package com.iamahsana.ossstudio

import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {
    @Test
    fun appVersionStartsAtInitialFoundation() {
        assertTrue(BuildConfig.VERSION_NAME.startsWith("0.1.0"))
    }
}
