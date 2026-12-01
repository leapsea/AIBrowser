package com.leapsea.aibrowser.data.model

import android.content.Context
import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.domain.model.ModelDecision
import com.leapsea.aibrowser.domain.model.ModelRequest
import com.leapsea.aibrowser.domain.model.ModelRuntime
import org.json.JSONObject

class AssetLinearModelRuntime(
    context: Context,
    assetPath: String = "models/intent_classifier_v1.json",
) : ModelRuntime {
    private val classifier: LinearIntentClassifier

    init {
        val modelJson = runCatching {
            context.assets.open(assetPath).bufferedReader().use { it.readText() }
        }.getOrElse { throw AppError.InvalidInput("无法加载内置意图模型") }
        classifier = parseModel(modelJson)
    }

    override fun classify(request: ModelRequest): ModelDecision = classifier.classify(request.text)

    private fun parseModel(json: String): LinearIntentClassifier {
        val root = runCatching { JSONObject(json) }
            .getOrElse { throw AppError.InvalidInput("内置意图模型格式无效") }
        if (root.optInt("version", -1) != 1) throw AppError.InvalidInput("不支持的模型版本")
        val labelsJson = root.getJSONObject("labels")
        val labels = buildMap {
            labelsJson.keys().forEach { name ->
                val labelJson = labelsJson.getJSONObject(name)
                val weightsJson = labelJson.getJSONObject("weights")
                val weights = buildMap {
                    weightsJson.keys().forEach { token -> put(token, weightsJson.getDouble(token)) }
                }
                put(name, LinearLabel(labelJson.optDouble("bias", 0.0), weights))
            }
        }
        return LinearIntentClassifier(labels)
    }
}

