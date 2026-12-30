package dev.gaury.serein.mochy

import java.net.URI
import java.net.URLEncoder

internal data class ProviderSpec(
    val toggleId: String,
    val fieldId: String,
    val label: String,
    val hintPath: String,
    val defaultEnabled: Boolean,
)

internal object SereinProviders {
    const val ToggleEphemera = "ephemeraEnabled"
    const val ToggleTidal = "tidalEnabled"
    const val ToggleAmazon = "amazonEnabled"
    const val ToggleApple = "appleEnabled"
    const val ToggleQobuz = "qobuzEnabled"

    const val FieldEphemera = "ephemeraUrl"
    const val FieldTidal = "tidalUrl"
    const val FieldAmazon = "amazonUrl"
    const val FieldApple = "appleUrl"
    const val FieldQobuz = "qobuzUrl"

    val AllowedHosts: Set<String> = setOf(
        "addon.serein.gaury.dev",
        "serein.gaury.dev",
        "serein-alt.gaury.dev",
    )

    val All: List<ProviderSpec> = listOf(
        ProviderSpec(ToggleEphemera, FieldEphemera, "Ephemera", "/addon/ephemera/", defaultEnabled = true),
        ProviderSpec(ToggleTidal, FieldTidal, "TIDAL", "/addon/tidal/", defaultEnabled = false),
        ProviderSpec(ToggleAmazon, FieldAmazon, "Amazon Music", "/addon/amazon-music/", defaultEnabled = false),
        ProviderSpec(ToggleApple, FieldApple, "Apple Music", "/addon/apple-music/", defaultEnabled = false),
        ProviderSpec(ToggleQobuz, FieldQobuz, "Qobuz", "/addon/qobuz/", defaultEnabled = false),
    )

    /** validates and normalizes a personal addon link down to its https base url without /manifest.json */
    fun normalizeAddonBase(raw: String): String? {
        var text = raw.trim()
        if (text.isEmpty() || text.length > 2048) return null
        if (text.any { it.code < 0x20 || it.code == 0x7F }) return null
        if (!text.contains("://")) {
            val bareHost = text.substringBefore('/').substringBefore(':').lowercase().trimEnd('.')
            if (bareHost !in AllowedHosts) return null
            text = "https://$text"
        }
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (!uri.rawUserInfo.isNullOrEmpty()) return null
        if (uri.port != -1 && uri.port != 443) return null
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
        if (host !in AllowedHosts) return null
        var path = uri.rawPath.orEmpty()
        if ('\\' in path || path.split('/').any { it == ".." || it == "." }) return null
        path = path.trimEnd('/')
        if (path.endsWith("/manifest.json", ignoreCase = true)) {
            path = path.dropLast("/manifest.json".length).trimEnd('/')
        }
        if (path.isEmpty()) return null
        return "https://$host$path"
    }

    /** ensures media and artwork urls are plain https without userinfo or control chars */
    fun isSafeMediaUrl(raw: String): Boolean {
        val text = raw.trim()
        if (text.isEmpty() || text.length > 4096) return false
        if (text.any { it.code < 0x20 || it.code == 0x7F }) return false
        val uri = runCatching { URI(text) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrBlank() &&
            uri.rawUserInfo.isNullOrEmpty()
    }

    fun encodeQueryComponent(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
