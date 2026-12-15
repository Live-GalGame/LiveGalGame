package com.jstone.livegalgame.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 第三方 AI 接入（OpenAI 兼容接口）。
 * API Key 只保存在本机 SharedPreferences，只发往用户自己配置的接口地址。
 */
data class AiConfig(
    // 默认 DeepSeek 预设：用户只需填 API Key
    val baseUrl: String = "https://api.deepseek.com/v1",
    val model: String = "deepseek-chat",
    val apiKey: String = "",
    val autoAnalyze: Boolean = false
)

data class AiOption(val text: String, val delta: Int)

object AiSettings {
    private const val PREFS = "ai_settings"

    fun load(context: Context): AiConfig {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return AiConfig(
            baseUrl = prefs.getString("base_url", null) ?: AiConfig().baseUrl,
            model = prefs.getString("model", null) ?: AiConfig().model,
            apiKey = prefs.getString("api_key", null) ?: "",
            autoAnalyze = prefs.getBoolean("auto_analyze", false)
        )
    }

    fun save(context: Context, config: AiConfig) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("base_url", config.baseUrl.trim())
            .putString("model", config.model.trim())
            .putString("api_key", config.apiKey.trim())
            .putBoolean("auto_analyze", config.autoAnalyze)
            .apply()
    }
}

object AiAnalyzer {

    /**
     * 根据最近识别到的对话，生成 3 个回复选项及好感度变化预测。
     * 失败时抛异常，message 为可直接展示给用户的原因。
     */
    suspend fun analyze(
        config: AiConfig,
        sentences: List<String>,
        affectionPercent: Int
    ): List<AiOption> = withContext(Dispatchers.IO) {
        require(config.apiKey.isNotBlank()) { "还没填 API Key，先点 AI设置" }
        val base = config.baseUrl.trim().trimEnd('/')
            .removeSuffix("/chat/completions")
        val url = URL("$base/chat/completions")

        val history = sentences.takeLast(10).joinToString("\n")
            .ifBlank { "（对方刚开口，还没识别到完整句子）" }
        val prompt = """
            你是恋爱互动教练。对方刚说的话（语音识别，可能有错字）：
            $history
            当前好感度：$affectionPercent%
            给出 3 个风格不同的回复选项（简短、口语、能直接说出口），
            并预测每个选项的好感度变化（-10 到 10 的整数）。
            只输出 JSON，不要任何解释：
            {"options":[{"text":"回复内容","delta":2},{"text":"...","delta":0},{"text":"...","delta":-1}]}
        """.trimIndent()

        val body = JSONObject().apply {
            put("model", config.model.trim())
            put("temperature", 0.9)
            put("max_tokens", 600)
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", "只输出 JSON。")
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", prompt)
                })
            })
            // 按服务商传思考参数：严格校验的端点收到未知参数会整单 400
            val baseLower = base.lowercase()
            val modelLower = config.model.trim().lowercase()
            when {
                baseLower.contains("deepseek") || modelLower.startsWith("deepseek") ||
                    baseLower.contains("bigmodel") || baseLower.contains("zhipu") ||
                    modelLower.startsWith("glm") ->
                    put("thinking", JSONObject().put("type", "disabled"))
                (baseLower.contains("api.openai.com")) &&
                    Regex("^(o1|o3|o4|gpt-5)").containsMatchIn(modelLower) ->
                    put("reasoning_effort", "low")
            }
        }

        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 60_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer ${config.apiKey.trim()}")
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val detail = runCatching {
                    JSONObject(text).optJSONObject("error")?.optString("message")
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: text.take(200)
                throw IllegalStateException("AI 接口报错 $code：$detail")
            }
            val content = JSONObject(text)
                .getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").getString("content")
            parseOptions(content)
        } finally {
            conn.disconnect()
        }
    }

    private fun parseOptions(content: String): List<AiOption> {
        val jsonText = content.substringAfter('{', "")
            .let { if (it.isEmpty()) content else "{$it" }
            .substringBeforeLast('}', "")
            .let { if (it.isEmpty()) content else "$it}" }
        val options = JSONObject(jsonText).getJSONArray("options")
        return (0 until options.length()).map { i ->
            val item = options.getJSONObject(i)
            AiOption(
                text = item.optString("text").trim(),
                delta = item.optInt("delta", 0).coerceIn(-10, 10)
            )
        }.filter { it.text.isNotBlank() }
            .ifEmpty { throw IllegalStateException("AI 没给出可用选项，换个模型试试") }
    }
}
