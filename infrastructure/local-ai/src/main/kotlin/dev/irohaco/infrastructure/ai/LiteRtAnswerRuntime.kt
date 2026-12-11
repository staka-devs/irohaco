package dev.irohaco.infrastructure.ai

import android.graphics.Bitmap
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.tool
import com.google.ai.edge.litertlm.ToolCall as LiteRtToolCall
import com.google.ai.edge.litertlm.ThinkingConfig
import dev.irohaco.core.contracts.AgentMessage
import dev.irohaco.core.contracts.AgentTool
import dev.irohaco.core.contracts.AiBackend
import dev.irohaco.core.contracts.AnswerRuntime
import dev.irohaco.core.contracts.AnswerSession
import dev.irohaco.core.contracts.ToolCall
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * An answer model with image input through LiteRT-LM (RAG-001): Gemma 4 or LFM3-VL. The language model and
 * the vision encoder run on the same [AiBackend]: on the CPU, four images took a model 11 s to read, on the
 * GPU 3 to 4 s (AnswerSpeedTest).
 */
class LiteRtAnswerRuntime(private val cacheDir: String) : AnswerRuntime {
    override fun load(modelPath: String, backend: AiBackend): AnswerSession {
        fun engineBackend(): Backend = when (backend) {
            AiBackend.GPU -> Backend.GPU()
            AiBackend.CPU -> Backend.CPU()
        }
        val engine = Engine(EngineConfig(modelPath, engineBackend(), engineBackend(), null, MAX_TOKENS, MAX_IMAGES, cacheDir))
        try {
            engine.initialize()
        } catch (e: Throwable) {
            engine.close()
            throw e
        }
        return Session(engine)
    }

    private class Session(private val engine: Engine) : AnswerSession {
        /**
         * The thoughts arrive apart from the answer, in the message's channels; they go first, inside <think>, so the
         * reply stays one string across the answer process's boundary and AskLibrary tells the two apart.
         */
        override suspend fun answer(instruction: String, images: List<ByteArray>, question: String, think: Boolean, onText: (String) -> Unit): String =
            conversation(instruction, if (think) THINKING else ThinkingConfig(false)).use { conversation ->
                val thought = StringBuilder()
                val reply = StringBuilder()
                fun whole() = (if (thought.isEmpty()) "" else "<think>$thought</think>") + reply
                conversation.sendMessageAsync(Contents.of(images.map { Content.ImageBytes(it) } + Content.Text(question))).collect { message ->
                    message.channels.values.forEach { thought.append(it) }
                    message.contents.contents.filterIsInstance<Content.Text>().forEach { reply.append(it.text) }
                    onText(whole())
                }
                whole()
            }

        // With an image, so the vision encoder is set up too before the first question with photos.
        override suspend fun warm() {
            conversation("Reply with OK.", ThinkingConfig(false)).use { it.sendMessage(Contents.of(Content.ImageBytes(BLANK), Content.Text("Hi"))) }
        }

        /**
         * A fresh conversation holding [messages] but the last, which is sent; the tools are described to the model and
         * run by the caller, not here. shortcut: each step reads the whole conversation again, a few seconds more per
         * step; keep one conversation across steps if that shows.
         */
        override suspend fun step(instruction: String, tools: List<AgentTool>, messages: List<AgentMessage>): AgentMessage.Reply {
            val config = ConversationConfig(
                systemInstruction = Contents.of(instruction),
                initialMessages = messages.dropLast(1).map(::message),
                tools = tools.map { tool(Described(it)) },
                automaticToolCalling = false,
                thinkingConfig = ThinkingConfig(false),
            )
            return engine.createConversation(config).use { conversation ->
                val reply = conversation.sendMessage(message(messages.last()))
                AgentMessage.Reply(
                    reply.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text },
                    reply.toolCalls.mapIndexed { i, call -> ToolCall("c$i", call.name, call.arguments) },
                    "",
                )
            }
        }

        private fun message(m: AgentMessage): Message = when (m) {
            is AgentMessage.Question -> Message.user(m.text)
            is AgentMessage.Reply -> Message.model(Contents.of(listOfNotNull(m.text.takeIf { it.isNotEmpty() }?.let(Content::Text))), m.calls.map { LiteRtToolCall(it.name, it.arguments) })
            is AgentMessage.Results -> Message.tool(Contents.of(m.results.map { Content.ToolResponse(it.name, it.text) } + m.results.flatMap { it.images }.map { Content.ImageBytes(it) }))
        }

        /** A tool the model is told about; the app runs it, so it is never executed here. */
        private class Described(private val tool: AgentTool) : OpenApiTool {
            override fun getToolDescriptionJsonString() =
                JSONObject().put("name", tool.name).put("description", tool.description).put("parameters", JSONObject(tool.schema)).toString()

            override fun execute(paramsJsonString: String): String = error("Tools run in the app")
        }

        private fun conversation(instruction: String, thinking: ThinkingConfig) =
            engine.createConversation(ConversationConfig(systemInstruction = Contents.of(instruction), thinkingConfig = thinking))

        override fun close() = engine.close()
    }

    private companion object {
        const val MAX_IMAGES = 4

        // Four images take about 1,024 tokens, the instruction and notes about 400, the thoughts at most THINK_TOKENS,
        // the answer the rest; 8,192 also loads, but nothing needs it. Measured with AnswerSpeedTest (tokens, think):
        // with four images the answer starts after 14 s (Gemma 4 E2B), 21 s (LFM3-VL 2B) and 32 s (Gemma 4 E4B) on
        // the GPU. A question the photos do not fit makes a model think up to the limit, about a minute with 512
        // or 1,024 alike, so the smaller limit is kept.
        const val MAX_TOKENS = 4096
        const val THINK_TOKENS = 512

        val THINKING = ThinkingConfig(true, THINK_TOKENS)

        val BLANK: ByteArray = ByteArrayOutputStream().also {
            Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it)
        }.toByteArray()
    }
}
