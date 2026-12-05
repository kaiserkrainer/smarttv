package tv.smartchannel

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.JsonOutputFormat
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.Tool
import com.anthropic.models.messages.WebFetchTool20260209
import com.anthropic.models.messages.WebSearchTool20260209
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration

/** Talking to Claude with the household's own Anthropic API key (entered in Settings). */
object Ai {
    @Volatile private var client: AnthropicClient? = null
    @Volatile private var clientKey = ""

    fun configured() = Settings.anthropic().isNotEmpty()

    private fun client(): AnthropicClient {
        val k = Settings.anthropic()
        synchronized(this) {
            if (client == null || k != clientKey) {
                client = AnthropicOkHttpClient.builder().apiKey(k).timeout(Duration.ofMinutes(10)).maxRetries(2).build()
                clientKey = k
            }
            return client!!
        }
    }

    /** null when the key is accepted, otherwise a short reason. A model list request is free. */
    fun test(): String? = try { client().models().list(); null }
        catch (e: UnauthorizedException) { "Anthropic didn't accept the key" }
        catch (e: Exception) { e.message ?: e.javaClass.simpleName }

    /** org.json -> plain Maps/Lists, which the SDK's JsonValue.from understands. */
    private fun plain(v: Any?): Any? = when (v) {
        is JSONObject -> v.keys().asSequence().associateWith { plain(v.get(it)) }
        is JSONArray -> (0 until v.length()).map { plain(v.get(it)) }
        JSONObject.NULL -> null
        else -> v
    }

    private fun base(effort: OutputConfig.Effort, format: JSONObject? = null): MessageCreateParams.Builder {
        val model = Settings.model()
        val oc = OutputConfig.builder().effort(effort)
        if (format != null) oc.format(JsonOutputFormat.builder().schema(JsonOutputFormat.Schema.builder()
            .putAllAdditionalProperties((plain(format) as Map<*, *>).entries.associate { it.key as String to JsonValue.from(it.value) }).build()).build())
        val b = MessageCreateParams.builder().model(model).maxTokens(32000L).outputConfig(oc.build())
        // if the model declines, let the API retry on another model (not offered for Haiku)
        if (!model.contains("haiku")) b.putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
            .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
        return b
    }

    /**
     * Claude researches on the web (search + fetch run on Anthropic's side) and hands back its answer by calling a
     * "submit" tool whose schema fixes the shape. Returns the submitted object, or null with the reason logged.
     */
    fun research(prompt: String, toolName: String, toolDescription: String, schema: JSONObject,
                 searches: Long = 4, fetches: Long = 4, effort: OutputConfig.Effort = OutputConfig.Effort.MEDIUM): JSONObject? {
        if (!configured()) { Engine.note("AI skipped: no Anthropic key in Settings"); return null }
        val props = plain(schema.getJSONObject("properties")) as Map<*, *>
        val submit = Tool.builder().name(toolName).description(toolDescription).strict(true)
            .inputSchema(Tool.InputSchema.builder()
                .properties(Tool.InputSchema.Properties.builder()
                    .putAllAdditionalProperties(props.entries.associate { it.key as String to JsonValue.from(it.value) }).build())
                .required(schema.getJSONArray("required").strings())
                .putAdditionalProperty("additionalProperties", JsonValue.from(false))
                .build())
            .build()
        val params = base(effort)
            .addTool(WebSearchTool20260209.builder().maxUses(searches).build())
            .addTool(WebFetchTool20260209.builder().maxUses(fetches).build())
            .addTool(submit)
            .addUserMessage(prompt)
        return guarded {
            repeat(10) {
                val resp = client().messages().create(params.build())
                val stop = resp.stopReason().orElse(null)
                if (stop == StopReason.REFUSAL) { Engine.note("AI declined the request"); return@guarded null }
                for (b in resp.content()) {
                    val tu = b.toolUse().orElse(null) ?: continue
                    if (tu.name() == toolName) return@guarded JSONObject(tu._input().convert(Map::class.java) as Map<*, *>)
                }
                params.addMessage(resp)
                when (stop) {
                    StopReason.PAUSE_TURN -> {}                        // a long server-side search: send it back to continue
                    StopReason.MAX_TOKENS -> { Engine.note("AI answer was cut off"); return@guarded null }
                    else -> params.addUserMessage("Please call $toolName now with what you found.")
                }
            }
            Engine.note("AI gave up without an answer"); null
        }
    }

    /** One answer in a fixed JSON shape, from the model's own knowledge (no web). */
    fun structured(prompt: String, schema: JSONObject, effort: OutputConfig.Effort = OutputConfig.Effort.LOW): JSONObject? {
        if (!configured()) return null
        return guarded {
            val resp = client().messages().create(base(effort, schema).addUserMessage(prompt).build())
            when (resp.stopReason().orElse(null)) {
                StopReason.REFUSAL -> { Engine.note("AI declined the request"); null }
                StopReason.MAX_TOKENS -> { Engine.note("AI answer was cut off"); null }
                else -> resp.content().firstNotNullOfOrNull { it.text().orElse(null)?.text() }?.let { JSONObject(it) }
            }
        }
    }

    private fun <T> guarded(fn: () -> T?): T? = try { fn() }
        catch (e: UnauthorizedException) { Engine.note("AI: Anthropic didn't accept the key"); null }
        catch (e: RateLimitException) { Engine.note("AI: rate limited, will try later"); null }
        catch (e: AnthropicServiceException) { Engine.note("AI error ${e.statusCode()}: ${e.message?.take(160)}"); null }
        catch (e: Exception) { Engine.note("AI failed: ${e.javaClass.simpleName} ${e.message?.take(160)}"); null }
}
