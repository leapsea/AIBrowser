package com.leapsea.aibrowser.domain.model

data class ModelRequest(val text: String)

data class ModelDecision(
    val label: String,
    val confidence: Double,
    val scores: Map<String, Double>,
)

interface ModelRuntime {
    fun classify(request: ModelRequest): ModelDecision
}

