package ru.enzolu.invest.llm

import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Duration
import okhttp3.OkHttpClient
import okhttp3.Request
import ru.enzolu.invest.domain.port.ProviderBudget
import ru.enzolu.invest.domain.port.ProviderBudgetSource
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/** Optional management read. It never participates in request admission or model calls. */
class OmniRouteBudgetClient(
    baseUrl: URI,
    apiKeyId: String,
    managementKey: String,
    private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(Duration.ofSeconds(5)).build(),
) : ProviderBudgetSource {
    init {
        val loopback = baseUrl.host == "127.0.0.1" || baseUrl.host == "::1" || baseUrl.host == "[::1]"
        require(baseUrl.isAbsolute && baseUrl.userInfo == null && baseUrl.host != null &&
            (baseUrl.scheme.equals("https", true) || baseUrl.scheme.equals("http", true) && loopback)) {
            "OmniRoute management URL must use HTTPS"
        }
    }
    private val id = apiKeyId.takeIf(String::isNotBlank) ?: invalid()
    private val key = managementKey.takeIf(String::isNotBlank) ?: invalid()
    private val endpoint = URI.create("${baseUrl.scheme}://${baseUrl.authority}/api/usage/budget?apiKeyId=" +
        URLEncoder.encode(id, StandardCharsets.UTF_8))

    override fun read(): ProviderBudget? = try {
        val request = Request.Builder().url(endpoint.toURL())
            .header("Authorization", "Bearer $key").get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body.string().takeIf { it.length <= 64_000 } ?: return null
            parse(JsonMapper.builder().build().readTree(body))
        }
    } catch (_: Exception) {
        null
    }

    private fun parse(root: JsonNode?): ProviderBudget? {
        if (root == null || !root.isObject) return null
        fun decimal(vararg names: String) = names.asSequence().mapNotNull { name ->
            root.get(name)?.takeIf { it.isNumber || it.isString }?.asString()?.toBigDecimalOrNull()
        }.firstOrNull()?.takeIf { it.signum() >= 0 }
        val rejection = sequenceOf("rejection", "rejected", "error", "message").mapNotNull { name ->
            root.get(name)?.takeIf { it.isTextual }?.asString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 300 }
        }.firstOrNull()
        return ProviderBudget(
            usedUsd = decimal("usedUsd", "used", "spend", "totalSpent"),
            limitUsd = decimal("limitUsd", "limit", "budget"),
            warningThreshold = decimal("warningThreshold", "warning_threshold"),
            rejection = rejection,
        )
    }

    private fun invalid(): Nothing = throw IllegalArgumentException("Provider management credentials are required")
}
