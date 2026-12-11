package dev.irohaco

import dev.irohaco.core.contracts.AgentMessage
import dev.irohaco.core.contracts.ToolCall
import dev.irohaco.core.contracts.ToolResult
import org.json.JSONArray
import org.json.JSONObject

/** A tool conversation as JSON, to cross into the answer process; the images go beside it, in the order the results hold them. */
internal object Wire {
    fun messages(messages: List<AgentMessage>): String = JSONArray(
        messages.map { m ->
            when (m) {
                is AgentMessage.Question -> JSONObject().put("question", m.text)
                is AgentMessage.Reply -> JSONObject(reply(m))
                is AgentMessage.Results -> JSONObject().put(
                    "results",
                    JSONArray(m.results.map { JSONObject().put("id", it.callId).put("name", it.name).put("text", it.text).put("images", it.images.size) }),
                )
            }
        },
    ).toString()

    fun messages(json: String, images: List<ByteArray>): List<AgentMessage> {
        val left = images.iterator()
        val array = JSONArray(json)
        return List(array.length()) { i ->
            val m = array.getJSONObject(i)
            when {
                m.has("question") -> AgentMessage.Question(m.getString("question"))
                m.has("results") -> AgentMessage.Results(
                    m.getJSONArray("results").objects().map { r ->
                        ToolResult(r.getString("id"), r.getString("name"), r.getString("text"), List(r.getInt("images")) { left.next() })
                    },
                )
                else -> reply(m.toString())
            }
        }
    }

    fun reply(reply: AgentMessage.Reply): String = JSONObject()
        .put("text", reply.text)
        .put("calls", JSONArray(reply.calls.map { JSONObject().put("id", it.id).put("name", it.name).put("arguments", JSONObject(it.arguments)) }))
        .toString()

    fun reply(json: String): AgentMessage.Reply {
        val m = JSONObject(json)
        val calls = m.getJSONArray("calls").objects().map { ToolCall(it.getString("id"), it.getString("name"), map(it.getJSONObject("arguments"))) }
        return AgentMessage.Reply(m.getString("text"), calls, "")
    }

    private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

    /** JSON read back into the maps, lists, strings, numbers and booleans a tool call's arguments are. */
    private fun map(o: JSONObject): Map<String, Any?> = o.keys().asSequence().associateWith { plain(o.get(it)) }

    private fun plain(value: Any?): Any? = when (value) {
        is JSONObject -> map(value)
        is JSONArray -> List(value.length()) { plain(value.get(it)) }
        JSONObject.NULL -> null
        else -> value
    }
}
