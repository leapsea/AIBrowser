package com.leapsea.aibrowser.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinearIntentClassifierTest {
    private val classifier = LinearIntentClassifier(
        mapOf(
            "general" to LinearLabel(0.2, emptyMap()),
            "search" to LinearLabel(0.0, mapOf("search" to 2.0)),
        )
    )

    @Test
    fun selectsWeightedIntent() {
        val decision = classifier.classify("Search results")
        assertEquals("search", decision.label)
        assertTrue(decision.confidence > 0.8)
    }

    @Test
    fun fallsBackToBias() {
        assertEquals("general", classifier.classify("unknown").label)
    }
}
