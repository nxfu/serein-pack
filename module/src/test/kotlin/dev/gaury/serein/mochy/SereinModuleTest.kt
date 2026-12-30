package dev.gaury.serein.mochy

import com.mochyy.mochymusic.module.AccountState
import com.mochyy.mochymusic.module.DiagnosticStep
import com.mochyy.mochymusic.module.HttpRequest
import com.mochyy.mochymusic.module.HttpResponse
import com.mochyy.mochymusic.module.ModuleFeature
import com.mochyy.mochymusic.module.ModuleHost
import com.mochyy.mochymusic.module.ModuleStorage
import com.mochyy.mochymusic.module.ResolveResult
import com.mochyy.mochymusic.module.StreamFormat
import com.mochyy.mochymusic.module.TrackQuery
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SereinModuleTest {

    private class FakeHost(
        private val responder: (HttpRequest) -> HttpResponse,
    ) : ModuleHost {
        val requests = mutableListOf<HttpRequest>()
        val logs = mutableListOf<String>()
        private val store = mutableMapOf<String, String>()

        override val storage: ModuleStorage = object : ModuleStorage {
            override fun get(key: String): String? = store[key]
            override fun set(key: String, value: String?) {
                if (value == null) store.remove(key) else store[key] = value
            }
        }

        override fun http(request: HttpRequest): HttpResponse {
            requests += request
            return responder(request)
        }

        override fun log(message: String) {
            logs += message
        }

        override val folder: File = File("/tmp")
    }

    @Test
    fun streamOnlyIdentityAndFieldDefaults() {
        val module = SereinModule()
        assertEquals("serein", module.info.id)
        assertEquals("https://serein.gaury.dev/assets/modules/serein-module.png", module.icon)
        assertEquals(setOf(ModuleFeature.AudioSource), module.adds)
        assertEquals(10, module.fields.size)
        assertEquals("true", module.fields.first { it.id == SereinModule.ToggleEphemera }.default)
        assertEquals("false", module.fields.first { it.id == SereinModule.ToggleTidal }.default)
        assertEquals("false", module.fields.first { it.id == SereinModule.ToggleAmazon }.default)
        assertEquals("false", module.fields.first { it.id == SereinModule.ToggleApple }.default)
        assertEquals("false", module.fields.first { it.id == SereinModule.ToggleQobuz }.default)
        assertEquals("/addon/ephemera/", module.fields.first { it.id == SereinModule.FieldEphemera }.hint)
        assertEquals("/addon/tidal/", module.fields.first { it.id == SereinModule.FieldTidal }.hint)
        assertEquals("/addon/amazon-music/", module.fields.first { it.id == SereinModule.FieldAmazon }.hint)
        assertEquals("/addon/apple-music/", module.fields.first { it.id == SereinModule.FieldApple }.hint)
        assertEquals("/addon/qobuz/", module.fields.first { it.id == SereinModule.FieldQobuz }.hint)
        assertNull(module.signIn)
    }

    @Test
    fun normalizeAddonBaseAcceptsAllowedSereinHosts() {
        assertEquals(
            "https://addon.serein.gaury.dev/addon/ephemera/c_tok000",
            SereinModule.normalizeAddonBase("https://addon.serein.gaury.dev/addon/ephemera/c_tok000/manifest.json"),
        )
        assertEquals(
            "https://serein.gaury.dev/addon/ephemera/c_tok123",
            SereinModule.normalizeAddonBase("https://serein.gaury.dev/addon/ephemera/c_tok123/manifest.json"),
        )
        assertEquals(
            "https://serein-alt.gaury.dev/addon/qobuz/tok456",
            SereinModule.normalizeAddonBase("  https://serein-alt.gaury.dev/addon/qobuz/tok456/  "),
        )
        assertEquals(
            "https://serein.gaury.dev/addon/tidal/tok789",
            SereinModule.normalizeAddonBase("serein.gaury.dev/addon/tidal/tok789/manifest.json?foo=bar"),
        )
        assertNull(SereinModule.normalizeAddonBase("http://serein.gaury.dev/addon/ephemera/c_tok123"))
        assertNull(SereinModule.normalizeAddonBase("https://evil.example/addon/ephemera/c_tok123"))
        assertNull(SereinModule.normalizeAddonBase("https://addon.serein.gaury.dev.evil.example/addon/ephemera/c_tok123"))
        assertNull(SereinModule.normalizeAddonBase("https://serein.gaury.dev/"))
        assertNull(SereinModule.normalizeAddonBase("https://serein.gaury.dev/addon/../secret"))
        assertNull(SereinModule.normalizeAddonBase("https://user:pass@serein.gaury.dev/addon/tidal/tok"))
    }

    @Test
    fun accountStateAndVerifyDoNotLeakTokens() = runBlocking {
        val token = "c_super_secret_token_value"
        val host = FakeHost { req ->
            when {
                req.url.endsWith("/addon/ephemera/$token/manifest.json") -> HttpResponse(
                    200,
                    """{"id":"music.serein.ephemera","name":"Serein · Ephemera","version":"1.1.0-beta.2","settings":[{"key":"quality","options":[{"value":"AUTO"},{"value":"LOSSLESS"},{"value":"HI_RES_LOSSLESS"}]}]}"""
                        .toByteArray(),
                )
                req.url.endsWith("/addon/qobuz/q_tok/manifest.json") -> HttpResponse(401, """{"error":"invalid_or_expired_addon_url"}""".toByteArray())
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val module = SereinModule().apply { attach(host) }
        assertTrue(module.accountState() is AccountState.Expired)

        module.onFields(
            mapOf(
                SereinModule.FieldEphemera to "https://serein.gaury.dev/addon/ephemera/$token/manifest.json",
                SereinModule.ToggleQobuz to "true",
                SereinModule.FieldQobuz to "https://serein-alt.gaury.dev/addon/qobuz/q_tok",
            ),
        )
        val state = module.verifyAccount()
        assertTrue(state is AccountState.SignedIn)
        val label = (state as AccountState.SignedIn).label
        assertTrue(label.contains("Ephemera"))
        assertTrue(label.contains("1.1.0-beta.2"))
        assertFalse(label.contains(token))
        assertFalse(label.contains("q_tok"))
    }

    @Test
    fun verifyAccountExpiresWhenAllLinksFail() = runBlocking {
        val host = FakeHost { HttpResponse(401, """{"error":"invalid_or_expired_addon_url"}""".toByteArray()) }
        val module = SereinModule().apply {
            attach(host)
            onFields(mapOf(SereinModule.FieldEphemera to "https://addon.serein.gaury.dev/addon/ephemera/c_bad"))
        }
        val state = module.verifyAccount()
        assertTrue(state is AccountState.Expired)
        val reason = (state as AccountState.Expired).reason
        assertTrue(reason.contains("Ephemera"))
        assertFalse(reason.contains("c_bad"))
    }

    @Test
    fun fallbackFromFailedProviderToQobuzAndParsesFlac() = runBlocking {
        val host = FakeHost { req ->
            when {
                req.url.contains("/addon/ephemera/") && req.url.endsWith("/manifest.json") -> HttpResponse(
                    200,
                    """{"version":"1.1.0-beta.2","settings":[{"key":"quality","options":[{"value":"AUTO"},{"value":"HI_RES_LOSSLESS"},{"value":"LOSSLESS"},{"value":"HIGH"}]}]}""".toByteArray(),
                )
                req.url.contains("/addon/ephemera/") && req.url.contains("/search?") -> HttpResponse(
                    503,
                    """{"error":"pool_unavailable"}""".toByteArray(),
                )
                req.url.contains("/addon/qobuz/") && req.url.endsWith("/manifest.json") -> HttpResponse(
                    200,
                    """{"version":"1.1.0-beta.2","settings":[{"key":"quality","options":[{"value":"auto"},{"value":"hires_96"},{"value":"cd"},{"value":"high"}]}]}""".toByteArray(),
                )
                req.url.contains("/addon/qobuz/") && req.url.contains("/search?") -> HttpResponse(
                    200,
                    """{"tracks":[{"id":"sq_123","title":"Midnight City","artist":"M83","album":"Hurry Up, We're Dreaming","duration":244,"isrc":"FR6V81100123"}]}""".toByteArray(),
                )
                req.url.contains("/addon/qobuz/") && req.url.contains("/stream/sq_123") -> HttpResponse(
                    200,
                    """{"url":"https://streaming-qobuz-std.akamaized.net/track.flac","format":"flac","codec":"flac","quality":"Hi-Res FLAC · 24-bit · 96 kHz","sampleRate":96000,"bitDepth":24,"encrypted":false}""".toByteArray(),
                )
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val module = SereinModule().apply {
            attach(host)
            onFields(
                mapOf(
                    SereinModule.FieldEphemera to "https://serein.gaury.dev/addon/ephemera/c_ephtok",
                    SereinModule.ToggleQobuz to "true",
                    SereinModule.FieldQobuz to "https://serein-alt.gaury.dev/addon/qobuz/qobtok",
                ),
            )
        }
        val steps = mutableListOf<DiagnosticStep>()
        val result = module.diagnose(
            TrackQuery(title = "Midnight City", artists = listOf("M83"), album = "Hurry Up, We're Dreaming", durationMs = 244_000L),
            mapOf(SereinModule.ChoiceQuality to SereinModule.OptionHiRes),
        ) { steps += it }
        assertTrue(result is ResolveResult.Found)
        val stream = (result as ResolveResult.Found).stream
        assertEquals("Serein · Qobuz", stream.sourceLabel)
        assertEquals(StreamFormat.Progressive, stream.format)
        assertEquals("FLAC", stream.codec)
        assertEquals(96000, stream.sampleRateHz)
        assertEquals("https://streaming-qobuz-std.akamaized.net/track.flac", stream.url)
        assertTrue(steps.any { it.name == "Ephemera" && it.ok == false })
        assertTrue(steps.any { it.name == "Qobuz" && it.ok == true })
        val qobuzStreamReq = host.requests.first { it.url.contains("/stream/sq_123") }
        assertTrue(qobuzStreamReq.url.contains("quality=hires_96"))
    }

    @Test
    fun evictsStaleCachedMatchAndRefetches() = runBlocking {
        var searchCount = 0
        var oldExpired = false
        val host = FakeHost { req ->
            when {
                req.url.endsWith("/manifest.json") -> HttpResponse(
                    200,
                    """{"version":"1.1.0-beta.2","settings":[{"key":"quality","options":[{"value":"AUTO"},{"value":"LOSSLESS"}]}]}""".toByteArray(),
                )
                req.url.contains("/search?") -> {
                    searchCount++
                    val id = if (searchCount == 1) "sr_old" else "sr_new"
                    HttpResponse(
                        200,
                        """{"tracks":[{"id":"$id","title":"Nights","artist":"Frank Ocean","duration":307}]}""".toByteArray(),
                    )
                }
                req.url.contains("/stream/sr_old") -> {
                    if (!oldExpired) {
                        HttpResponse(
                            200,
                            """{"url":"https://im-cf.manifest.tidal.com/tracks/old.mpd","format":"dash","codec":"flac","encrypted":false,"sampleRate":44100,"bitDepth":16}""".toByteArray(),
                        )
                    } else {
                        HttpResponse(404, ByteArray(0))
                    }
                }
                req.url.contains("/stream/sr_new") -> HttpResponse(
                    200,
                    """{"url":"https://im-cf.manifest.tidal.com/tracks/new.mpd","format":"dash","codec":"flac","encrypted":false,"sampleRate":44100,"bitDepth":16}""".toByteArray(),
                )
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val module = SereinModule().apply {
            attach(host)
            onFields(
                mapOf(
                    SereinModule.ToggleTidal to "true",
                    SereinModule.FieldTidal to "https://serein.gaury.dev/addon/tidal/ttok",
                ),
            )
        }
        val query = TrackQuery("Nights", listOf("Frank Ocean"), durationMs = 307_000L)
        val first = module.resolve(query, emptyMap())
        assertTrue(first is ResolveResult.Found)
        assertEquals("sr_old", (first as ResolveResult.Found).stream.matched.id)
        assertEquals(1, searchCount)

        oldExpired = true
        val second = module.resolve(query, emptyMap())
        assertTrue(second is ResolveResult.Found)
        val stream = (second as ResolveResult.Found).stream
        assertEquals(StreamFormat.Dash, stream.format)
        assertEquals("FLAC", stream.codec)
        assertEquals(2, searchCount)
        assertNotNull(stream.matched.id)
        assertEquals("sr_new", stream.matched.id)
    }

    @Test
    fun rejectsEncryptedStream() = runBlocking {
        val host = FakeHost { req ->
            when {
                req.url.endsWith("/manifest.json") -> HttpResponse(200, """{"version":"1.1.0-beta.2"}""".toByteArray())
                req.url.contains("/search?") -> HttpResponse(
                    200,
                    """{"tracks":[{"id":"enc1","title":"Song","artist":"Artist","duration":180}]}""".toByteArray(),
                )
                req.url.contains("/stream/enc1") -> HttpResponse(
                    200,
                    """{"url":"https://serein.gaury.dev/media/enc1","encrypted":true,"format":"flac"}""".toByteArray(),
                )
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val module = SereinModule().apply {
            attach(host)
            onFields(
                mapOf(
                    SereinModule.ToggleAmazon to "true",
                    SereinModule.FieldAmazon to "https://serein.gaury.dev/addon/amazon-music/atok",
                ),
            )
        }
        val result = module.resolve(TrackQuery("Song", listOf("Artist"), durationMs = 180_000L), emptyMap())
        assertTrue(result is ResolveResult.NotFound)
    }

    @Test
    fun restoresSavedLinksAfterSandboxReattach() {
        val host = FakeHost { HttpResponse(404, ByteArray(0)) }
        val first = SereinModule().apply {
            attach(host)
            onFields(mapOf(SereinModule.FieldEphemera to "https://addon.serein.gaury.dev/addon/ephemera/c_tok"))
        }
        assertTrue(first.accountState() is AccountState.SignedIn)

        // simulate PackSandbox restart: a new instance is attached without calling onFields()
        val restarted = SereinModule().apply { attach(host) }
        val state = restarted.accountState()
        assertTrue(state is AccountState.SignedIn)
        assertTrue((state as AccountState.SignedIn).label.contains("Ephemera"))
        assertFalse(state.label.contains("c_tok"))

        // clearing the field removes the persisted link too
        restarted.onFields(mapOf(SereinModule.FieldEphemera to ""))
        val afterClear = SereinModule().apply { attach(host) }
        assertTrue(afterClear.accountState() is AccountState.Expired)
    }

    @Test
    fun disabledAddonIsSkippedWithoutLosingSavedLink() {
        val host = FakeHost { HttpResponse(200, """{"tracks":[]}""".toByteArray()) }
        val module = SereinModule().apply {
            attach(host)
            onFields(mapOf(SereinModule.FieldTidal to "https://addon.serein.gaury.dev/addon/tidal/ttok"))
        }
        assertTrue(module.accountState() is AccountState.Expired)

        module.onFields(
            mapOf(
                SereinModule.ToggleTidal to "true",
                SereinModule.FieldTidal to "https://addon.serein.gaury.dev/addon/tidal/ttok",
            ),
        )
        val state = module.accountState()
        assertTrue(state is AccountState.SignedIn)
        assertEquals("TIDAL", (state as AccountState.SignedIn).label)
    }

    @Test
    fun codecMapsAtmosAndStereoParamsAndHlsStreams() {
        val manifest = ManifestInfo(
            name = "Serein · TIDAL",
            version = "1.1.0-beta.2",
            qualityOptions = listOf("AUTO", "HI_RES_LOSSLESS", "DOLBY_ATMOS", "LOSSLESS", "HIGH"),
            hasAtmosSetting = true,
            atmosOptions = listOf("off"),
        )
        assertEquals(
            "quality=DOLBY_ATMOS&atmos=auto",
            SereinCodec.buildQualityParams(manifest, SereinModule.OptionLossless, atmos = true),
        )
        assertEquals(
            "quality=LOSSLESS&atmos=off",
            SereinCodec.buildQualityParams(manifest, SereinModule.OptionLossless, atmos = false),
        )

        val row = com.mochyy.mochymusic.module.CatalogTrack("1", "Track", "Artist")
        val hlsJson = SereinCodec.parseObject(
            """{"url":"https://is1-ssl.mzstatic.com/stream.m3u8","codec":"ec+3","sampleRate":48,"atmos":true}""",
        )!!
        val stream = SereinCodec.buildSourceStream("Apple Music", row, "https://is1-ssl.mzstatic.com/stream.m3u8", hlsJson, 0.9f)
        assertEquals(StreamFormat.Hls, stream.format)
        assertEquals("DOLBY ATMOS", stream.codec)
        assertEquals(48_000, stream.sampleRateHz)
    }

    @Test
    fun safeHttpDoesNotLogTokenOnException() = runBlocking {
        val secret = "c_do_not_log_this_token"
        val host = FakeHost { throw RuntimeException("boom") }
        val module = SereinModule().apply {
            attach(host)
            onFields(mapOf(SereinModule.FieldEphemera to "https://addon.serein.gaury.dev/addon/ephemera/$secret"))
        }
        val state = module.verifyAccount()
        assertTrue(state is AccountState.Expired)
        assertTrue(host.logs.isNotEmpty())
        assertTrue(host.logs.none { secret in it })
    }
}
