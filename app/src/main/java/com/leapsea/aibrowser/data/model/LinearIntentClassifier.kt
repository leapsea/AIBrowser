package com.leapsea.aibrowser.data.model

import com.leapsea.aibrowser.domain.model.ModelDecision
import kotlin.math.exp

data class LinearLabel(
    val bias: Double,
    val weights: Map<String, Double>,
)

class LinearIntentClassifier(
    private val labels: Map<String, LinearLabel>,
) {
    init {
        require(labels.isNotEmpty()) { "模型至少需要一个标签" }
    }

    fun classify(text: String): ModelDecision {
        val tokens = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.isNotBlank() }
            .groupingBy { it }
            .eachCount()

        val logits = labels.mapValues { (_, label) ->
            label.bias + tokens.entries.sumOf { (token, count) ->
                (label.weights[token] ?: 0.0) * count
            }
        }
        val maxLogit = logits.values.max()
        val exponentials = logits.mapValues { (_, value) -> exp(value - maxLogit) }
        val total = exponentials.values.sum()
        val probabilities = exponentials.mapValues { (_, value) -> value / total }
        val winner = probabilities.maxBy { it.value }
        return ModelDecision(winner.key, winner.value, probabilities)
    }
}

