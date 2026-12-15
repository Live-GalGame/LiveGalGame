package com.jstone.livegalgame.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 第三方 AI 接入。支持三种兼容协议：
 * - openai：POST {base}/chat/completions，Bearer 鉴权（DeepSeek/智谱/OpenAI 等）
 * - anthropic：POST {base}/v1/messages，x-api-key 鉴权
 * - responses：POST {base}/responses，Bearer 鉴权（OpenAI Responses API）
 * API Key 只保存在本机，只发往用户自己配置的接口地址。
 */
data class AiConfig(
    val protocol: String = "openai",
    // 默认 DeepSeek 预设：用户只需填 API Key
    val baseUrl: String = "https://api.deepseek.com/v1",
    val model: String = "deepseek-chat",
    val apiKey: String = "",
    // 默认常驻监听：对方每说完一句自动分析，选完回复继续听下一句
    val autoAnalyze: Boolean = true
)

data class AiOption(val text: String, val delta: Int)

object AiSettings {
    private const val PREFS = "ai_settings"

    fun load(context: Context): AiConfig {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return AiConfig(
            protocol = prefs.getString("protocol", null) ?: AiConfig().protocol,
            baseUrl = prefs.getString("base_url", null) ?: AiConfig().baseUrl,
            model = prefs.getString("model", null) ?: AiConfig().model,
            apiKey = prefs.getString("api_key", null) ?: "",
            autoAnalyze = prefs.getBoolean("auto_analyze", true)
        )
    }

    fun save(context: Context, config: AiConfig) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("protocol", config.protocol)
            .putString("base_url", config.baseUrl.trim())
            .putString("model", config.model.trim())
            .putString("api_key", config.apiKey.trim())
            .putBoolean("auto_analyze", config.autoAnalyze)
            .apply()
    }
}

object AiAnalyzer {

    private fun baseOf(config: AiConfig): String =
        config.baseUrl.trim().trimEnd('/')
            .removeSuffix("/chat/completions")
            .removeSuffix("/messages")
            .removeSuffix("/responses")

    private fun open(
        config: AiConfig,
        path: String,
        method: String
    ): HttpURLConnection {
        val conn = URL(baseOf(config) + path).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 15_000
        conn.readTimeout = 60_000
        conn.setRequestProperty("Content-Type", "application/json")
        if (config.protocol == "anthropic") {
            conn.setRequestProperty("x-api-key", config.apiKey.trim())
            conn.setRequestProperty("anthropic-version", "2023-06-01")
        } else {
            conn.setRequestProperty("Authorization", "Bearer ${config.apiKey.trim()}")
        }
        return conn
    }

    private fun requestText(conn: HttpURLConnection, body: JSONObject?): String {
        try {
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use {
                    it.write(body.toString().toByteArray(Charsets.UTF_8))
                }
            }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val detail = runCatching {
                    val json = JSONObject(text)
                    json.optJSONObject("error")?.optString("message")
                        ?.takeIf { it.isNotBlank() }
                        ?: json.optString("message").takeIf { it.isNotBlank() }
                }.getOrNull() ?: text.take(200)
                throw IllegalStateException("AI 接口报错 $code：$detail")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }

    /** 拉取接口的模型列表（GET /models），失败抛带原因的异常。 */
    suspend fun fetchModels(config: AiConfig): List<String> =
        withContext(Dispatchers.IO) {
            require(config.apiKey.isNotBlank()) { "先填 API Key" }
            val path = if (config.protocol == "anthropic") "/v1/models" else "/models"
            val json = JSONObject(requestText(open(config, path, "GET"), null))
            val data = json.optJSONArray("data") ?: JSONArray()
            (0 until data.length())
                .mapNotNull { data.optJSONObject(it)?.optString("id") }
                .filter { it.isNotBlank() }
                .ifEmpty { throw IllegalStateException("接口没返回模型列表，手动填模型名吧") }
        }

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
        val model = config.model.trim()

        val content = when (config.protocol) {
            "anthropic" -> {
                val body = JSONObject().apply {
                    put("model", model)
                    put("max_tokens", 600)
                    put("system", "只输出 JSON。")
                    put("messages", JSONArray().put(JSONObject().apply {
                        put("role", "user")
                        put("content", prompt)
                    }))
                }
                val json = JSONObject(requestText(open(config, "/v1/messages", "POST"), body))
                val blocks = json.getJSONArray("content")
                (0 until blocks.length())
                    .mapNotNull { blocks.optJSONObject(it)?.optString("text") }
                    .joinToString("")
            }
            "responses" -> {
                val body = JSONObject().apply {
                    put("model", model)
                    put("instructions", "只输出 JSON。")
                    put("input", prompt)
                    put("max_output_tokens", 600)
                }
                val json = JSONObject(requestText(open(config, "/responses", "POST"), body))
                json.optString("output_text").takeIf { it.isNotBlank() }
                    ?: run {
                        val output = json.optJSONArray("output") ?: JSONArray()
                        buildString {
                            for (i in 0 until output.length()) {
                                val parts = output.optJSONObject(i)
                                    ?.optJSONArray("content") ?: continue
                                for (j in 0 until parts.length()) {
                                    append(parts.optJSONObject(j)?.optString("text") ?: "")
                                }
                            }
                        }
                    }
            }
            else -> {
                val body = JSONObject().apply {
                    put("model", model)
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
                    val baseLower = baseOf(config).lowercase()
                    val modelLower = model.lowercase()
                    when {
                        baseLower.contains("deepseek") || modelLower.startsWith("deepseek") ||
                            baseLower.contains("bigmodel") || baseLower.contains("zhipu") ||
                            modelLower.startsWith("glm") ->
                            put("thinking", JSONObject().put("type", "disabled"))
                        baseLower.contains("api.openai.com") &&
                            Regex("^(o1|o3|o4|gpt-5)").containsMatchIn(modelLower) ->
                            put("reasoning_effort", "low")
                    }
                }
                JSONObject(requestText(open(config, "/chat/completions", "POST"), body))
                    .getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").getString("content")
            }
        }
        parseOptions(content)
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
