package dev.gaury.serein.mochy

import com.mochyy.mochymusic.module.CatalogTrack
import com.mochyy.mochymusic.module.HttpResponse
import com.mochyy.mochymusic.module.MatchedTrack
import com.mochyy.mochymusic.module.SourceStream
import com.mochyy.mochymusic.module.StreamFormat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

internal object SereinCodec {
    private const val AtmosCodec = "DOLBY ATMOS"
    private const val MaxSearchRows = 80

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val DefaultTierNames = mapOf(
        SereinModule.OptionAuto to "AUTO",
        SereinModule.OptionHiRes to "HI_RES_LOSSLESS",
        SereinModule.OptionLossless to "LOSSLESS",
        SereinModule.OptionHigh to "HIGH",
        SereinModule.OptionLow to "LOW",
    )

    private val HiResWords = Regex("""hi[-_ ]?res|24[-_ ]?bit|max|\buhd\b""", RegexOption.IGNORE_CASE)
    private val LosslessWords = Regex("""lossless|flac|alac|hi[-_ ]?fi|\bcd\b|\bhd\b|16[-_ ]?bit""", RegexOption.IGNORE_CASE)
    private val HighWords = Regex("""high|320|256|normal|standard""", RegexOption.IGNORE_CASE)
    private val LowWords = Regex("""low|96|128|min""", RegexOption.IGNORE_CASE)
    private val AtmosOnWords = Regex("""auto|on|1|true|yes|always""", RegexOption.IGNORE_CASE)
    private val AtmosOffWords = Regex("""off|0|false|no|none|never|stereo""", RegexOption.IGNORE_CASE)
    private val AtmosWords = Regex("""atmos|joc|ec\+3""", RegexOption.IGNORE_CASE)
    private val KhzPattern = Regex("""([\d.]+)\s*kHz""", RegexOption.IGNORE_CASE)
    private val BitsPattern = Regex("""(\d{2})\s*-?\s*bit""", RegexOption.IGNORE_CASE)

    fun parseObject(text: String): JsonObject? =
        runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()

    fun extractInlineError(root: JsonObject): String? {
        val error = (root["error"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?: (root["error"] as? JsonObject)?.str("message")
        return error?.trim()?.take(180)?.filterNot(Char::isISOControl)?.takeIf { it.isNotEmpty() }
    }

    fun extractError(response: HttpResponse, root: JsonObject?): String {
        val message = root?.let(::extractInlineError)
            ?: root?.str("message")?.trim()?.take(180)?.filterNot(Char::isISOControl)?.takeIf { it.isNotEmpty() }
        return when {
            message != null -> message
            response.code == 401 || response.code == 403 -> "Link expired or unauthorized (${response.code})"
            response.code == 429 -> "Rate limited (429)"
            else -> "HTTP ${response.code}"
        }
    }

    fun parseManifest(root: JsonObject): ManifestInfo {
        val name = root.str("name").orEmpty()
        val version = root.str("version").orEmpty()
        val qualityOptions = ArrayList<String>()
        var hasAtmosSetting = false
        val atmosOptions = ArrayList<String>()
        (root["settings"] as? JsonArray)?.forEach { el ->
            val obj = el as? JsonObject ?: return@forEach
            val key = obj.str("key")?.lowercase() ?: return@forEach
            val opts = (obj["options"] as? JsonArray)?.mapNotNull { option ->
                ((option as? JsonObject)?.get("value") as? JsonPrimitive)?.contentOrNull
                    ?: (option as? JsonPrimitive)?.contentOrNull
            }.orEmpty()
            when (key) {
                "quality" -> qualityOptions += opts
                "atmos" -> {
                    hasAtmosSetting = true
                    atmosOptions += opts
                }
            }
        }
        return ManifestInfo(name, version, qualityOptions, hasAtmosSetting, atmosOptions)
    }

    fun parseSearchRows(root: JsonObject): Pair<List<CatalogTrack>, Map<String, JsonObject>> {
        val arr = root["tracks"] as? JsonArray ?: return emptyList<CatalogTrack>() to emptyMap()
        val rows = ArrayList<CatalogTrack>(minOf(arr.size, MaxSearchRows))
        val inline = HashMap<String, JsonObject>()
        for (el in arr.take(MaxSearchRows)) {
            val obj = el as? JsonObject ?: continue
            val id = obj.str("id")?.trim()?.takeIf { it.isNotEmpty() && it.length <= 512 && it != "." && it != ".." }
                ?: continue
            val title = obj.str("title")?.trim()?.take(300)?.takeIf { it.isNotEmpty() } ?: continue
            val artist = obj.str("artist").orEmpty().take(300)
            val album = obj.str("album")?.take(300)
            val durationMs = (obj["duration"] as? JsonPrimitive)?.doubleOrNull
                ?.takeIf { it > 0.0 && it.isFinite() }
                // serein reports seconds, but tolerate millisecond payloads from custom forks
                ?.let { if (it > 10_000.0) it.toLong() else (it * 1000.0).toLong() }
            val isrc = obj.str("isrc")
            val artwork = listOf("artworkURL", "albumArtworkURL", "artwork", "coverUrl", "cover")
                .firstNotNullOfOrNull { key -> obj.str(key)?.takeIf(SereinProviders::isSafeMediaUrl) }
            if (obj.str("streamURL")?.takeIf(SereinProviders::isSafeMediaUrl) != null) {
                inline[id] = obj
            }
            rows += CatalogTrack(id, title, artist, album, durationMs, isrc, artwork)
        }
        return rows.distinctBy { it.id } to inline
    }

    fun isEncrypted(obj: JsonObject): Boolean {
        val field = obj["encrypted"] as? JsonPrimitive ?: return false
        return field.booleanOrNull ?: (field.contentOrNull !in setOf(null, "", "false", "none"))
    }

    fun buildSourceStream(
        providerLabel: String,
        row: CatalogTrack,
        url: String,
        answer: JsonObject,
        confidence: Float,
    ): SourceStream {
        val stated = listOfNotNull(answer.str("manifest"), answer.str("mediaType"), answer.str("format"))
            .joinToString(" ")
            .lowercase()
        val format = when {
            "hls" in stated || "m3u8" in stated || ".m3u8" in url.lowercase() -> StreamFormat.Hls
            "dash" in stated || "mpd" in stated || ".mpd" in url.lowercase() -> StreamFormat.Dash
            else -> StreamFormat.Progressive
        }
        val named = codecName(
            answer.str("codec")
                ?: answer.str("fileCodec")
                ?: answer.str("format")
                ?: url.substringBefore('?').substringAfterLast('.', ""),
        )
        val codec = if (answer.marksAtmos() && (named == null || named == "E-AC-3")) AtmosCodec else named
        val qualityText = listOfNotNull(answer.str("quality"), answer.str("streamQuality"), answer.str("audioQuality"))
            .joinToString(" ")
        val rate = (answer["sampleRate"] as? JsonPrimitive)?.doubleOrNull
            ?.takeIf { it > 0 && it.isFinite() }
            ?.let { if (it < 1000.0) (it * 1000.0).toInt() else it.toInt() }
            ?: KhzPattern.find(qualityText)?.groupValues?.get(1)?.toDoubleOrNull()?.let { (it * 1000.0).toInt() }
        val bits = (answer["bitDepth"] as? JsonPrimitive)?.doubleOrNull
            ?.takeIf { it > 0 && it.isFinite() }
            ?.toInt()
            ?: BitsPattern.find(qualityText)?.groupValues?.get(1)?.toIntOrNull()
        val statedQuality = listOfNotNull(answer.str("quality"), answer.str("audioQuality"))
            .firstOrNull { it.isNotBlank() }
        val label = statedQuality ?: listOfNotNull(
            codec,
            bits?.let { "$it-bit" },
            rate?.let { "${it / 1000.0} kHz".replace(".0 ", " ") },
        ).joinToString(" · ").ifEmpty { "Stream" }
        return SourceStream(
            url = url,
            format = format,
            sourceLabel = "Serein · $providerLabel",
            qualityLabel = label,
            codec = codec,
            sampleRateHz = rate,
            matched = MatchedTrack(row.id, row.title, row.artist, row.album, row.durationMs, confidence),
        )
    }

    fun buildQualityParams(manifest: ManifestInfo?, tier: String, atmos: Boolean): String {
        val params = LinkedHashMap<String, String>()
        val offered = manifest?.qualityOptions.orEmpty()
        params["quality"] = if (atmos) {
            offered.firstOrNull { AtmosWords.containsMatchIn(it) } ?: mapQuality(offered, tier)
        } else {
            mapQuality(offered, tier)
        }
        if (atmos) {
            params["atmos"] = manifest?.atmosOptions?.firstOrNull { AtmosOnWords.matches(it) } ?: "auto"
        } else if (manifest?.hasAtmosSetting == true) {
            params["atmos"] = manifest.atmosOptions.firstOrNull { AtmosOffWords.matches(it) } ?: "off"
        }
        return params.entries.joinToString("&") { (k, v) ->
            "${SereinProviders.encodeQueryComponent(k)}=${SereinProviders.encodeQueryComponent(v)}"
        }
    }

    private fun mapQuality(offered: List<String>, tier: String): String {
        if (offered.isEmpty()) return DefaultTierNames.getValue(tier)
        if (tier == SereinModule.OptionAuto) {
            return offered.firstOrNull { it.equals("AUTO", ignoreCase = true) }
                ?: offered.firstOrNull()
                ?: DefaultTierNames.getValue(tier)
        }
        val hiRes = offered.filter { HiResWords.containsMatchIn(it) }
        val lossless = offered.filter { LosslessWords.containsMatchIn(it) && it !in hiRes }
        val exactLossless = lossless.filterNot { it.contains("auto", ignoreCase = true) }
        val lossy = offered.filter { it !in hiRes && it !in lossless && !AtmosWords.containsMatchIn(it) }
        val high = lossy.firstOrNull { HighWords.containsMatchIn(it) }
        return when (tier) {
            SereinModule.OptionHiRes -> hiRes.firstOrNull() ?: exactLossless.firstOrNull() ?: lossless.firstOrNull()
            SereinModule.OptionLossless -> exactLossless.firstOrNull() ?: lossless.firstOrNull() ?: hiRes.firstOrNull()
            SereinModule.OptionLow -> lossy.firstOrNull { LowWords.containsMatchIn(it) } ?: high
            else -> high ?: lossy.firstOrNull()
        } ?: offered.first()
    }

    private fun JsonObject.marksAtmos(): Boolean {
        if ((this["atmos"] as? JsonPrimitive)?.booleanOrNull == true) return true
        val modes = (this["audioModes"] as? JsonArray)
            ?.joinToString(" ") { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }
        val text = listOfNotNull(
            str("audioMode"),
            modes,
            str("audioQuality"),
            str("quality"),
            str("streamQuality"),
            str("codec"),
            str("format"),
        ).joinToString(" ")
        return AtmosWords.containsMatchIn(text)
    }

    private fun codecName(raw: String): String? = when (raw.lowercase().trim()) {
        "flac" -> "FLAC"
        "alac" -> "ALAC"
        "aac", "mp4a", "m4a", "mp4" -> "AAC"
        "opus", "webm" -> "Opus"
        "mp3", "mpeg" -> "MP3"
        "eac3-joc", "eac3_joc", "ec3-joc", "ec+3", "atmos" -> AtmosCodec
        "eac3", "ec-3", "e-ac-3" -> "E-AC-3"
        "ac3", "ac-3" -> "AC-3"
        else -> null
    }

    internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}
