package com.leapsea.aibrowser.data.download.tasks

import org.json.JSONObject

/** 请求头以普通 JSON 存储；读取时复用领域校验，防止损坏数据进入 HTTP 引擎。 */
internal object DownloadRequestHeadersJsonCodec {
    fun encode(headers: Map<String, String>): String = JSONObject().apply {
        headers.forEach { (name, value) -> put(name, value) }
    }.toString()

    fun decode(raw: String): Map<String, String> {
        // JSONObject 键迭代后仍由领域策略复验，Codec 不自行放宽损坏数据。
        val json = JSONObject(raw)
        return buildMap {
            json.keys().forEach { name -> put(name, json.getString(name)) }
        }
    }
}
