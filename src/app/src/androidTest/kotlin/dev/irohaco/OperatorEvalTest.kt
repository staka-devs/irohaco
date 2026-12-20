package dev.irohaco

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.tool
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * How well a small model turns a request for photos into one call of a search tool, and how fast, on the device.
 * Runs only with `path` = a model file the app can read, so CI skips it; `backend` = cpu (default) or gpu.
 * Each case logs the call under the tag OperatorEval; the dates are read by the app's rules, so they are not scored.
 */
@RunWith(AndroidJUnit4::class)
class OperatorEvalTest {
    private val args = InstrumentationRegistry.getArguments()

    @Test
    fun readsRequestsAsSearches() {
        val model = args.getString("path")?.let(::File)
        if (model == null || !model.exists()) {
            Log.i(TAG, "no model at ${model?.path}")
            return
        }
        val backend = if (args.getString("backend") == "gpu") Backend.GPU() else Backend.CPU()
        var start = SystemClock.elapsedRealtime()
        Engine(EngineConfig(model.path, backend, null, null, 1024, null, InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.path)).use { engine ->
            engine.initialize()
            Log.i(TAG, "load ${SystemClock.elapsedRealtime() - start} ms")
            var right = 0
            CASES.forEach { (question, expected) ->
                start = SystemClock.elapsedRealtime()
                val config = ConversationConfig(
                    systemInstruction = Contents.of(if (args.getString("shots") != null) INSTRUCTION + SHOTS else INSTRUCTION),
                    tools = listOf(tool(Search)),
                    automaticToolCalling = false,
                    thinkingConfig = ThinkingConfig(false),
                )
                val reply = engine.createConversation(config).use { it.sendMessage(Message.user(question)) }
                val ms = SystemClock.elapsedRealtime() - start
                val call = reply.toolCalls.firstOrNull()
                val got = call?.arguments.orEmpty()
                val ok = call?.name == "search_photos" && expected.all { (k, v) -> got[k]?.toString()?.contains(v) == true }
                if (ok) right++
                Log.i(TAG, "${if (ok) "OK" else "NG"} ${ms}ms $question -> ${call?.name} $got ${reply.contents.toString().replace('\n', ' ').take(120)}")
            }
            Log.i(TAG, "score $right/${CASES.size}")
        }
    }

    private object Search : OpenApiTool {
        override fun getToolDescriptionJsonString() = JSONObject(
            """{"name": "search_photos", "description": "Shows the user's photos and videos that match. Call it for every request.",
              "parameters": {"type": "object", "properties": {
                "keywords": {"type": "string", "description": "What is in the photos, in the user's language. Leave out dates, places and words such as photo or video."},
                "place": {"type": "string", "description": "A place name the request names, as written"},
                "media": {"type": "string", "enum": ["photo", "video", "any"], "description": "photo when the request says photo, video when it says video, else any"}},
              "required": ["keywords"]}}""",
        ).toString()

        override fun execute(paramsJsonString: String) = error("Not run")
    }

    private companion object {
        const val TAG = "OperatorEval"
        const val INSTRUCTION = "You are a model that can do function calling with the following functions"

        /** Examples that do not overlap the cases, for `shots`. */
        const val SHOTS = """
Every message asks to see the user's photos: always call search_photos, never reply in text. Copy the words as written; do not translate.
Examples:
"先週のバーベキューの写真" -> search_photos(keywords="バーベキュー", media="photo")
"金沢で見た兼六園" -> search_photos(keywords="兼六園", place="金沢")
"ペンギンの動画" -> search_photos(keywords="ペンギン", media="video")
"領収書" -> search_photos(keywords="領収書", media="any")
"beach in Hawaii" -> search_photos(keywords="beach", place="Hawaii", media="any")"""

        /** A request and the arguments its call must hold; a value is matched as a part of the argument. */
        val CASES = listOf(
            "去年の夏の花火の写真" to mapOf("keywords" to "花火", "media" to "photo"),
            "花火の動画" to mapOf("keywords" to "花火", "media" to "video"),
            "猫" to mapOf("keywords" to "猫"),
            "海に沈む夕日" to mapOf("keywords" to "夕日"),
            "京都で撮った紅葉" to mapOf("keywords" to "紅葉", "place" to "京都"),
            "大阪の夜景の写真" to mapOf("keywords" to "夜景", "place" to "大阪"),
            "子どもの運動会の動画" to mapOf("keywords" to "運動会", "media" to "video"),
            "先月食べたラーメン" to mapOf("keywords" to "ラーメン"),
            "2023年のクリスマスケーキ" to mapOf("keywords" to "ケーキ"),
            "沖縄のビーチ" to mapOf("keywords" to "ビーチ", "place" to "沖縄"),
            "雪だるまの写真を見せて" to mapOf("keywords" to "雪だるま", "media" to "photo"),
            "犬と散歩している写真" to mapOf("keywords" to "犬", "media" to "photo"),
            "富士山" to mapOf("keywords" to "富士山"),
            "東京タワーの写真" to mapOf("keywords" to "東京タワー", "media" to "photo"),
            "誕生日パーティー" to mapOf("keywords" to "誕生日"),
            "去年の桜" to mapOf("keywords" to "桜"),
            "北海道で食べた寿司" to mapOf("keywords" to "寿司", "place" to "北海道"),
            "ホワイトボードの写真" to mapOf("keywords" to "ホワイトボード", "media" to "photo"),
            "レシートを探して" to mapOf("keywords" to "レシート"),
            "スクリーンショット" to mapOf("keywords" to "スクリーンショット"),
            "夏祭りの浴衣" to mapOf("keywords" to "浴衣"),
            "山登りの動画" to mapOf("keywords" to "山", "media" to "video"),
            "パリのエッフェル塔" to mapOf("keywords" to "エッフェル塔", "place" to "パリ"),
            "車の写真" to mapOf("keywords" to "車", "media" to "photo"),
            "おととしの花見" to mapOf("keywords" to "花見"),
            "結婚式の写真" to mapOf("keywords" to "結婚式", "media" to "photo"),
            "神戸の港の夜" to mapOf("keywords" to "港", "place" to "神戸"),
            "Fireworks last summer" to mapOf("keywords" to "ireworks"),
            "videos of my cat" to mapOf("keywords" to "cat", "media" to "video"),
            "名古屋城" to mapOf("keywords" to "名古屋城"),
        )
    }
}
