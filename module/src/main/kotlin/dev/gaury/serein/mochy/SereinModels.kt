package dev.gaury.serein.mochy

import com.mochyy.mochymusic.module.CatalogTrack
import com.mochyy.mochymusic.module.SourceStream
import kotlinx.serialization.json.JsonObject

internal data class ConfiguredProvider(val provider: ProviderSpec, val base: String)

internal data class ManifestInfo(
    val name: String,
    val version: String,
    val qualityOptions: List<String>,
    val hasAtmosSetting: Boolean,
    val atmosOptions: List<String>,
)

internal data class CachedManifest(val info: ManifestInfo, val fetchedAt: Long)

internal data class CachedMatch(val track: CatalogTrack, val storedAt: Long)

internal data class CachedDirect(val obj: JsonObject, val storedAt: Long)

internal sealed interface ManifestFetch {
    data class Ok(val info: ManifestInfo) : ManifestFetch
    data class Failed(val reason: String) : ManifestFetch
}

internal sealed interface SearchFetch {
    data class Ok(val rows: List<CatalogTrack>, val inlineStreams: Map<String, JsonObject>) : SearchFetch
    data class Failed(val reason: String) : SearchFetch
}

internal sealed interface StreamAttempt {
    data class Found(val stream: SourceStream) : StreamAttempt
    data object Stale : StreamAttempt
    data object NotPlayable : StreamAttempt
    data class Unavailable(val reason: String) : StreamAttempt
}
