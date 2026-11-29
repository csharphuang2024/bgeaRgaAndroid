package io.github.csharphuang2024.bgeargaandroid.data

import org.json.JSONArray
import org.json.JSONObject

/** 对话消息的 JSON 编解码（存进 conversations.messages_json）。 */
object ChatJson {

    fun encode(messages: List<ChatMessage>): String {
        val array = JSONArray()
        for (message in messages) {
            val item = JSONObject()
            item.put("q", message.question)
            message.answer?.let { item.put("a", it) }
            message.error?.let { item.put("e", it) }
            val results = JSONArray()
            for (result in message.results) {
                results.put(
                    JSONObject()
                        .put("s", result.source)
                        .put("i", result.chunkIndex)
                        .put("t", result.text)
                        .put("d", result.distance)
                        .put("id", result.documentId)
                        .put("k", result.kind),
                )
            }
            item.put("r", results)
            array.put(item)
        }
        return array.toString()
    }

    fun decode(json: String): List<ChatMessage> {
        val array = runCatching { JSONArray(json) }.getOrElse { return emptyList() }
        val messages = ArrayList<ChatMessage>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val results = ArrayList<SearchResult>()
            val resultArray = item.optJSONArray("r") ?: JSONArray()
            for (r in 0 until resultArray.length()) {
                val obj = resultArray.optJSONObject(r) ?: continue
                results.add(
                    SearchResult(
                        source = obj.optString("s"),
                        chunkIndex = obj.optInt("i"),
                        text = obj.optString("t"),
                        distance = obj.optDouble("d"),
                        documentId = obj.optLong("id"),
                        kind = obj.optString("k", "TEXT"),
                    ),
                )
            }
            messages.add(
                ChatMessage(
                    question = item.optString("q"),
                    answer = item.optString("a").takeIf { it.isNotEmpty() },
                    results = results,
                    error = item.optString("e").takeIf { it.isNotEmpty() },
                ),
            )
        }
        return messages
    }

    fun previewTitle(messages: List<ChatMessage>): String {
        val first = messages.firstOrNull()?.question.orEmpty().trim().replace('\n', ' ')
        if (first.isEmpty()) return "新对话"
        return if (first.length <= 24) first else first.take(24) + "…"
    }
}
