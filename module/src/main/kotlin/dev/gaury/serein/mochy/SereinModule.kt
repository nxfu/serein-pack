package dev.gaury.serein.mochy

import com.mochyy.mochymusic.module.AccountState
import com.mochyy.mochymusic.module.CatalogTrack
import com.mochyy.mochymusic.module.DiagnosticStep
import com.mochyy.mochymusic.module.FieldKind
import com.mochyy.mochymusic.module.HttpRequest
import com.mochyy.mochymusic.module.HttpResponse
import com.mochyy.mochymusic.module.ModuleArt
import com.mochyy.mochymusic.module.ModuleChoice
import com.mochyy.mochymusic.module.ModuleFeature
import com.mochyy.mochymusic.module.ModuleField
import com.mochyy.mochymusic.module.ModuleFields
import com.mochyy.mochymusic.module.ModuleHost
import com.mochyy.mochymusic.module.ModuleInfo
import com.mochyy.mochymusic.module.ResolveResult
import com.mochyy.mochymusic.module.SourceModule
import com.mochyy.mochymusic.module.StreamOption
import com.mochyy.mochymusic.module.TrackMatcher
import com.mochyy.mochymusic.module.TrackQuery
import dev.gaury.serein.mochy.SereinCodec.str
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Mochy Music stream module for personal Serein addon links.
 * Tries enabled addons in order: Ephemera, TIDAL, Amazon Music, Apple Music, Qobuz.
 */
class SereinModule : SourceModule, ModuleFields, ModuleArt {

    override val info = ModuleInfo(
        id = ModuleId,
        name = "Serein",
        version = ModuleVersion,
        description = "Stream from your personal Serein addon links (Ephemera, TIDAL, Amazon Music, Apple Music, and Qobuz) with automatic fallback.",
        sourceUrl = "https://serein.gaury.dev",
        author = "Serein",
    )

    override val icon: String = "https://serein.gaury.dev/assets/modules/serein-module.png"
    override val banner: String? = null

    override val adds: Set<ModuleFeature> = setOf(ModuleFeature.AudioSource)

    override val fields: List<ModuleField> = SereinProviders.All.flatMapIndexed { index, provider ->
        listOf(
            ModuleField(
                id = provider.toggleId,
                label = "Enable ${provider.label}",
                kind = FieldKind.Toggle,
                default = provider.defaultEnabled.toString(),
                description = if (index == 0) {
                    "Included in Serein playback fallback (Ephemera → TIDAL → Amazon Music → Apple Music → Qobuz)."
                } else {
                    "Turn on to include ${provider.label} in Serein playback fallback."
                },
            ),
            ModuleField(
                id = provider.fieldId,
                label = "${provider.label} link",
                kind = FieldKind.Text,
                hint = provider.hintPath,
                description = if (index == 0) {
                    "Paste your personal link from addon.serein.gaury.dev, serein.gaury.dev, or serein-alt.gaury.dev. Update anytime without reinstalling."
                } else {
                    ""
                },
            ),
        )
    }

    override val choices: List<ModuleChoice> = listOf(
        ModuleChoice(
            ChoiceQuality,
            "Quality",
            listOf(
                StreamOption(OptionAuto, "Auto", "Best available quality from each linked addon"),
                StreamOption(OptionHiRes, "Hi-Res", "24-bit Hi-Res FLAC or ALAC when available"),
                StreamOption(OptionLossless, "Lossless", "16-bit or 24-bit lossless audio"),
                StreamOption(OptionHigh, "High", "High bitrate lossy (320 / 256 kbps)"),
                StreamOption(OptionLow, "Low", "Data-saving lossy"),
            ),
        ),
        ModuleChoice(
            ChoiceMix,
            "Mix",
            listOf(
                StreamOption(OptionStereo, "Stereo", "Standard stereo mix"),
                StreamOption(OptionAtmos, "Dolby Atmos", "Request spatial Dolby Atmos when supported"),
            ),
        ),
    )

    private lateinit var host: ModuleHost

    @Volatile
    private var anyEnabled: Boolean = true

    @Volatile
    private var configured: List<ConfiguredProvider> = emptyList()

    @Volatile
    private var invalidLabels: List<String> = emptyList()

    private val manifests = ConcurrentHashMap<String, CachedManifest>()
    private val matches = ConcurrentHashMap<String, CachedMatch>()
    private val misses = ConcurrentHashMap<String, Long>()
    private val directStreams = ConcurrentHashMap<String, CachedDirect>()

    override fun attach(host: ModuleHost) {
        this.host = host
        // sandbox restarts re-attach without replaying onFields, so restore saved values here
        val saved = HashMap<String, String>(SereinProviders.All.size * 2)
        for (provider in SereinProviders.All) {
            host.storage.get(storageKey(provider.toggleId))?.let { saved[provider.toggleId] = it }
            host.storage.get(storageKey(provider.fieldId))?.let { saved[provider.fieldId] = it }
        }
        if (saved.isNotEmpty()) {
            applyFields(saved, persist = false)
        }
    }

    override fun onFields(values: Map<String, String>) {
        applyFields(values, persist = ::host.isInitialized)
    }

    private fun applyFields(values: Map<String, String>, persist: Boolean) {
        val nextConfigured = ArrayList<ConfiguredProvider>(SereinProviders.All.size)
        val nextInvalid = ArrayList<String>()
        var nextAnyEnabled = false
        for (provider in SereinProviders.All) {
            val enabledRaw = values[provider.toggleId]?.trim()
            val enabled = enabledRaw?.equals("true", ignoreCase = true) ?: provider.defaultEnabled
            val raw = values[provider.fieldId].orEmpty().trim()
            if (persist) {
                runCatching {
                    host.storage.set(storageKey(provider.toggleId), enabled.toString())
                    host.storage.set(storageKey(provider.fieldId), raw.ifEmpty { null })
                }
            }
            if (!enabled) continue
            nextAnyEnabled = true
            if (raw.isEmpty()) continue
            val base = SereinProviders.normalizeAddonBase(raw)
            if (base == null) {
                nextInvalid += provider.label
            } else {
                nextConfigured += ConfiguredProvider(provider, base)
            }
        }
        if (nextConfigured != configured || nextInvalid != invalidLabels || nextAnyEnabled != anyEnabled) {
            if (configured.map { it.base }.toSet() != nextConfigured.map { it.base }.toSet()) {
                clearCaches()
            }
            anyEnabled = nextAnyEnabled
            configured = nextConfigured
            invalidLabels = nextInvalid
        }
    }

    override fun accountState(): AccountState {
        val active = configured
        if (active.isNotEmpty()) {
            val labels = active.joinToString(", ") { it.provider.label }
            return if (invalidLabels.isEmpty()) {
                AccountState.SignedIn(labels)
            } else {
                AccountState.SignedIn("$labels · check ${invalidLabels.joinToString(", ")}")
            }
        }
        if (!anyEnabled) {
            return AccountState.Expired("Enable at least one Serein addon under this module's options")
        }
        if (invalidLabels.isNotEmpty()) {
            return AccountState.Expired(
                "Use an https://addon.serein.gaury.dev, serein.gaury.dev, or serein-alt.gaury.dev addon link (${invalidLabels.joinToString(", ")})",
            )
        }
        return AccountState.Expired("Paste a link for an enabled Serein addon under this module's options")
    }

    override suspend fun verifyAccount(): AccountState {
        val active = configured
        if (active.isEmpty()) return accountState()
        val ok = ArrayList<String>(active.size)
        val failed = ArrayList<String>()
        for (entry in active) {
            when (val res = fetchManifest(entry.base)) {
                is ManifestFetch.Ok -> {
                    putBounded(manifests, entry.base, CachedManifest(res.info, System.currentTimeMillis()), MaxManifests)
                    val ver = res.info.version.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                    ok += "${entry.provider.label}$ver"
                }
                is ManifestFetch.Failed -> failed += "${entry.provider.label}: ${res.reason}"
            }
        }
        if (ok.isEmpty()) {
            return AccountState.Expired(failed.joinToString(" · ").ifBlank { "No Serein links responded" })
        }
        val summary = buildString {
            append(ok.joinToString(", "))
            append(" ready")
            if (failed.isNotEmpty()) append(" · ").append(failed.joinToString(", "))
            if (invalidLabels.isNotEmpty()) append(" · invalid: ").append(invalidLabels.joinToString(", "))
        }
        return AccountState.SignedIn(summary)
    }

    override fun signOut() {
        clearCaches()
    }

    override suspend fun resolve(track: TrackQuery, picks: Map<String, String>): ResolveResult =
        diagnose(track, picks, Quiet)

    override suspend fun diagnose(
        track: TrackQuery,
        picks: Map<String, String>,
        report: (DiagnosticStep) -> Unit,
    ): ResolveResult {
        val active = configured
        if (active.isEmpty()) {
            val msg = (accountState() as? AccountState.Expired)?.reason
                ?: "Paste a link for an enabled Serein addon under this module's options"
            report(DiagnosticStep("Links", false, msg))
            return ResolveResult.Unavailable(msg)
        }
        val tier = picks[ChoiceQuality]?.takeIf { it in KnownTiers } ?: OptionAuto
        val atmos = picks[ChoiceMix] == OptionAtmos
        var sawUnavailable = false
        var lastReason = "No matching recording on Serein"

        for (entry in active) {
            when (val result = resolveOnProvider(entry, track, tier, atmos, report)) {
                is ResolveResult.Found -> return result
                is ResolveResult.Unavailable -> {
                    sawUnavailable = true
                    lastReason = result.reason
                }
                is ResolveResult.NotFound -> lastReason = result.reason
            }
        }
        return if (sawUnavailable) ResolveResult.Unavailable(lastReason) else ResolveResult.NotFound(lastReason)
    }

    private fun resolveOnProvider(
        entry: ConfiguredProvider,
        track: TrackQuery,
        tier: String,
        atmos: Boolean,
        report: (DiagnosticStep) -> Unit,
    ): ResolveResult {
        val label = entry.provider.label
        val cacheKey = buildCacheKey(entry.base, track, tier, atmos)
        val now = System.currentTimeMillis()
        misses[cacheKey]?.let { missedAt ->
            if (now - missedAt in 0 until MissMemoryMs) {
                val reason = "Not on $label"
                report(DiagnosticStep(label, false, reason))
                return ResolveResult.NotFound(reason)
            }
            misses.remove(cacheKey, missedAt)
        }

        val manifest = getOrFetchManifest(entry.base)
        val params = SereinCodec.buildQualityParams(manifest, tier, atmos)
        val tried = HashSet<String>()
        var failure: String? = null

        val cached = matches[cacheKey]?.takeIf { now - it.storedAt in 0 until MatchMemoryMs }?.track
        if (cached != null) {
            report(DiagnosticStep(label, null, "Opening cached match…"))
            when (val attempt = fetchStream(entry, cached, params, tier, atmos, TrackMatcher.score(track, cached))) {
                is StreamAttempt.Found -> {
                    report(DiagnosticStep(label, true, "${cached.title} · ${attempt.stream.qualityLabel}"))
                    return ResolveResult.Found(attempt.stream)
                }
                is StreamAttempt.Unavailable -> failure = attempt.reason
                StreamAttempt.Stale, StreamAttempt.NotPlayable -> {
                    matches.remove(cacheKey)
                    directStreams.remove(directKey(entry.base, cached.id, tier, atmos))
                }
            }
            tried += cached.id
        }

        report(DiagnosticStep(label, null, "Searching $label…"))
        var foundAnyRows = false
        for (q in searchQueries(track)) {
            val rows = when (val search = searchProvider(entry.base, q, track, params, tier, atmos)) {
                is SearchFetch.Ok -> {
                    val storedAt = System.currentTimeMillis()
                    search.inlineStreams.forEach { (id, obj) ->
                        putBounded(directStreams, directKey(entry.base, id, tier, atmos), CachedDirect(obj, storedAt), MaxDirectStreams)
                    }
                    search.rows
                }
                is SearchFetch.Failed -> {
                    failure = search.reason
                    break
                }
            }
            if (rows.isEmpty()) continue
            foundAnyRows = true
            val ranked = TrackMatcher.ranked(track, rows)
            val threshold = maxOf(0.70f, (ranked.firstOrNull()?.score ?: 0f) - 0.08f)
            val candidates = ranked.filter { candidate ->
                val d = candidate.track.durationMs
                candidate.score >= threshold && (d == null || track.durationMs == null || abs(d - track.durationMs!!) <= DurationToleranceMs)
            }
            for (candidate in candidates) {
                if (tried.size >= MaxStreamAttemptsPerProvider) break
                val row = candidate.track
                if (!tried.add(row.id)) continue
                when (val attempt = fetchStream(entry, row, params, tier, atmos, candidate.score)) {
                    is StreamAttempt.Found -> {
                        putBounded(matches, cacheKey, CachedMatch(row, System.currentTimeMillis()), MaxMatches)
                        report(DiagnosticStep(label, true, "${row.title} · ${attempt.stream.qualityLabel}"))
                        return ResolveResult.Found(attempt.stream)
                    }
                    is StreamAttempt.Unavailable -> failure = attempt.reason
                    StreamAttempt.Stale, StreamAttempt.NotPlayable -> {
                        directStreams.remove(directKey(entry.base, row.id, tier, atmos))
                    }
                }
            }
            // stop after the first query that returned rows so per-member search quota is preserved
            if (foundAnyRows || failure != null || tried.size >= MaxStreamAttemptsPerProvider) break
        }

        if (failure != null) {
            report(DiagnosticStep(label, false, failure))
            return ResolveResult.Unavailable("$label: $failure")
        }
        val reason = if (!foundAnyRows && tried.isEmpty()) {
            "No matching recording on $label"
        } else {
            "No playable stream on $label"
        }
        report(DiagnosticStep(label, false, reason))
        if (tried.isEmpty()) {
            putBounded(misses, cacheKey, System.currentTimeMillis(), MaxMisses)
        }
        return ResolveResult.NotFound(reason)
    }

    private fun searchQueries(track: TrackQuery): List<String> {
        val core = TrackMatcher.core(track.title).ifBlank { track.title.trim() }
        val leadArtist = track.artists.firstOrNull()?.trim().orEmpty()
        val full = listOf(leadArtist, core).filter { it.isNotEmpty() }.joinToString(" ").trim()
        return listOf(full, core).filter { it.isNotEmpty() }.distinct()
    }

    private fun searchProvider(
        base: String,
        query: String,
        track: TrackQuery,
        params: String,
        tier: String,
        atmos: Boolean,
    ): SearchFetch {
        val url = buildString {
            append(base)
            append("/search?q=").append(SereinProviders.encodeQueryComponent(query))
            append("&title=").append(SereinProviders.encodeQueryComponent(track.title))
            track.artists.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let {
                append("&artist=").append(SereinProviders.encodeQueryComponent(it))
            }
            track.isrc?.trim()?.takeIf { it.isNotEmpty() }?.let {
                append("&isrc=").append(SereinProviders.encodeQueryComponent(it))
            }
            if (params.isNotEmpty()) append('&').append(params)
        }
        val response = safeHttp(url) ?: return SearchFetch.Failed("Network error")
        val root = SereinCodec.parseObject(response.text)
        if (!response.ok || root == null) {
            return SearchFetch.Failed(SereinCodec.extractError(response, root))
        }
        SereinCodec.extractInlineError(root)?.let { return SearchFetch.Failed(it) }
        val (rows, inline) = SereinCodec.parseSearchRows(root)
        return SearchFetch.Ok(rows, inline)
    }

    private fun fetchStream(
        entry: ConfiguredProvider,
        row: CatalogTrack,
        params: String,
        tier: String,
        atmos: Boolean,
        confidence: Float,
    ): StreamAttempt {
        val cachedDirect = directStreams[directKey(entry.base, row.id, tier, atmos)]
            ?.takeIf { System.currentTimeMillis() - it.storedAt in 0 until DirectStreamMemoryMs }
            ?.obj
        val answer = cachedDirect ?: run {
            val url = buildString {
                append(entry.base)
                append("/stream/").append(SereinProviders.encodeQueryComponent(row.id))
                if (params.isNotEmpty()) append('?').append(params)
            }
            val response = safeHttp(url) ?: return StreamAttempt.Unavailable("Network error")
            if (response.code == 404 || response.code == 410) return StreamAttempt.Stale
            val root = SereinCodec.parseObject(response.text)
            if (!response.ok || root == null) {
                val msg = SereinCodec.extractError(response, root)
                return if (response.code == 401 || response.code == 403 || response.code == 429 || response.code >= 500) {
                    StreamAttempt.Unavailable(msg)
                } else {
                    StreamAttempt.NotPlayable
                }
            }
            SereinCodec.extractInlineError(root)?.let { return StreamAttempt.Unavailable(it) }
            root
        }

        if (SereinCodec.isEncrypted(answer)) return StreamAttempt.NotPlayable
        val mediaUrl = (cachedDirect?.str("streamURL") ?: answer.str("url"))
            ?.takeIf(SereinProviders::isSafeMediaUrl)
            ?: return StreamAttempt.NotPlayable
        return StreamAttempt.Found(SereinCodec.buildSourceStream(entry.provider.label, row, mediaUrl, answer, confidence))
    }

    private fun getOrFetchManifest(base: String): ManifestInfo? {
        val now = System.currentTimeMillis()
        manifests[base]?.let { cached ->
            if (now - cached.fetchedAt in 0 until ManifestMemoryMs) return cached.info
        }
        return when (val fetched = fetchManifest(base)) {
            is ManifestFetch.Ok -> {
                putBounded(manifests, base, CachedManifest(fetched.info, now), MaxManifests)
                fetched.info
            }
            is ManifestFetch.Failed -> manifests[base]?.info
        }
    }

    private fun fetchManifest(base: String): ManifestFetch {
        val response = safeHttp("$base/manifest.json") ?: return ManifestFetch.Failed("Network error")
        val root = SereinCodec.parseObject(response.text)
        if (!response.ok || root == null) {
            return ManifestFetch.Failed(SereinCodec.extractError(response, root))
        }
        return ManifestFetch.Ok(SereinCodec.parseManifest(root))
    }

    private fun safeHttp(url: String): HttpResponse? = try {
        host.http(HttpRequest(url, headers = ApiHeaders))
    } catch (e: Exception) {
        // never log raw addon urls because they contain personal tokens
        val safeHost = runCatching { URI(url).host }.getOrNull().orEmpty()
        host.log("Request to $safeHost failed: ${e.javaClass.simpleName}")
        null
    }

    private fun storageKey(fieldId: String): String = "serein_field_$fieldId"

    private fun buildCacheKey(base: String, track: TrackQuery, tier: String, atmos: Boolean): String =
        listOf(base, track.title, track.artists, track.album, track.durationMs, track.isrc, tier, atmos).joinToString("|")

    private fun directKey(base: String, id: String, tier: String, atmos: Boolean): String =
        "$base|$tier|$atmos|$id"

    private fun <V : Any> putBounded(map: ConcurrentHashMap<String, V>, key: String, value: V, maxSize: Int) {
        if (map.size >= maxSize && !map.containsKey(key)) {
            map.keys.firstOrNull()?.let { map.remove(it) }
        }
        map[key] = value
    }

    private fun clearCaches() {
        manifests.clear()
        matches.clear()
        misses.clear()
        directStreams.clear()
    }

    companion object {
        const val ModuleId = "serein"
        const val ModuleVersion = "1.0.4"

        const val ToggleEphemera = SereinProviders.ToggleEphemera
        const val ToggleTidal = SereinProviders.ToggleTidal
        const val ToggleAmazon = SereinProviders.ToggleAmazon
        const val ToggleApple = SereinProviders.ToggleApple
        const val ToggleQobuz = SereinProviders.ToggleQobuz

        const val FieldEphemera = SereinProviders.FieldEphemera
        const val FieldTidal = SereinProviders.FieldTidal
        const val FieldAmazon = SereinProviders.FieldAmazon
        const val FieldApple = SereinProviders.FieldApple
        const val FieldQobuz = SereinProviders.FieldQobuz

        const val ChoiceQuality = "quality"
        const val ChoiceMix = "mix"

        const val OptionAuto = "auto"
        const val OptionHiRes = "hires"
        const val OptionLossless = "lossless"
        const val OptionHigh = "high"
        const val OptionLow = "low"
        const val OptionStereo = "stereo"
        const val OptionAtmos = "atmos"

        val AllowedHosts: Set<String> = SereinProviders.AllowedHosts

        private const val DurationToleranceMs = 5_000L
        private const val MaxStreamAttemptsPerProvider = 3
        private const val ManifestMemoryMs = 30L * 60 * 1000
        private const val MatchMemoryMs = 30L * 60 * 1000
        private const val MissMemoryMs = 15L * 60 * 1000
        private const val DirectStreamMemoryMs = 60L * 1000
        private const val MaxManifests = 16
        private const val MaxMatches = 256
        private const val MaxMisses = 256
        private const val MaxDirectStreams = 128

        private val KnownTiers = setOf(OptionAuto, OptionHiRes, OptionLossless, OptionHigh, OptionLow)
        private val ApiHeaders = mapOf(
            "Accept" to "application/json",
            "User-Agent" to "Mochy (Serein module $ModuleVersion)",
        )
        private val Quiet: (DiagnosticStep) -> Unit = {}

        internal fun normalizeAddonBase(raw: String): String? = SereinProviders.normalizeAddonBase(raw)

        internal fun isSafeMediaUrl(raw: String): Boolean = SereinProviders.isSafeMediaUrl(raw)
    }
}
