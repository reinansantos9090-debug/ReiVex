package com.reivex.browser.downloads

import android.content.Context
import com.reivex.browser.downloads.BrowserMediaPackagePolicy.Filter
import com.reivex.browser.downloads.BrowserMediaPackagePolicy.SizeFilter
import com.reivex.browser.downloads.BrowserPackageAdvancedFilters.SizeUnit
import com.reivex.browser.downloads.BrowserPackageFilterPresetPolicy.Preset
import com.reivex.browser.downloads.BrowserPackageFilterPresetStore.Change
import com.reivex.browser.profiles.BrowserProfileRepository
import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class BrowserPackageFilterPresetsTest {
    private fun parsed(codec: String = "AVC1.640028") = BrowserPackageAdvancedFilters.parse(
        "MP4, MKV", "private.example.test", true, "0,001", "2", SizeUnit.KB,
        "video/*", "0,125", "20", BrowserCaptureSourceEvidence.Source.PAGE_OR_PLAYER_HINT,
        hlsPeakMin = "10.125", hlsPeakMax = "100.5", hlsFpsMin = "29.970",
        hlsFpsMax = "100", hlsCodec = codec,
    )

    private fun filters() = checkNotNull(BrowserPackageFilterPresetPolicy.fromFilters(Filter.VIDEO, SizeFilter.KNOWN, parsed()))

    @Test fun storesOnlyNormalizedAllowlistedFiltersAndNoRawOrigin() {
        val settings = filters()
        val saved = listOf(Preset("Vídeos leves", settings))
        val encoded = BrowserPackageFilterPresetCodec.encode(saved)
        assertFalse(encoded.contains("private.example.test"))
        assertFalse(encoded.contains("includeSubdomains"))
        assertFalse(encoded.contains("cookies"))
        assertFalse(encoded.contains("query"))
        assertFalse(encoded.contains("http"))
        assertFalse(encoded.contains("AVC1"))
        assertEquals(saved, BrowserPackageFilterPresetCodec.decode(encoded))
        assertEquals("0.001", settings.sizeText(settings.minimumBytes))
        assertEquals("10.125", settings.peakText(settings.minimumPeak))
        assertEquals("29.97", settings.fpsText(settings.minimumFps))
        assertNull(BrowserPackageFilterPresetPolicy.fromFilters(Filter.VIDEO, SizeFilter.KNOWN, parsed("private.example.test")))
        assertNull(BrowserPackageFilterPresetPolicy.fromFilters(Filter.VIDEO, SizeFilter.KNOWN, parsed("avc1.secret.test")))
        assertEquals("av01.0.08m.08", BrowserPackageFilterPresetPolicy.fromFilters(
            Filter.VIDEO, SizeFilter.KNOWN, parsed("av01.0.08M.08"),
        )?.codec)
        assertNull(BrowserPackageFilterPresetPolicy.name("https://secret.example.test/x"))
    }

    @Test fun rejectsMalformedOversizedOrUnrecognizedStoredData() {
        val stored = BrowserPackageFilterPresetCodec.encode(listOf(Preset("Alpha", filters())))
        assertEquals(emptyList<Preset>(), BrowserPackageFilterPresetCodec.decode("x"))
        assertEquals(emptyList<Preset>(), BrowserPackageFilterPresetCodec.decode(" ".repeat(16_385)))
        val tooMany = JSONArray()
        repeat(9) { tooMany.put(JSONArray(stored).getJSONObject(0)) }
        assertTrue(BrowserPackageFilterPresetCodec.decode(tooMany.toString()).isEmpty())
        val mixed = JSONArray(stored).apply {
            put(getJSONObject(0).let { org.json.JSONObject(it.toString()).put("name", "ALPHA") })
            put(getJSONObject(0).let { org.json.JSONObject(it.toString()).put("name", "Beta").put("domain", "secret.example.test") })
            put(getJSONObject(0).let { org.json.JSONObject(it.toString()).put("name", "Gamma").put("minBytes", "1") })
            put(getJSONObject(0).let { org.json.JSONObject(it.toString()).put("name", "Delta").put("minPeak", -1) })
            put(getJSONObject(0).let { org.json.JSONObject(it.toString()).put("name", "Epsilon").put("type", "bogus") })
            put(getJSONObject(0).let { org.json.JSONObject(it.toString()).put("name", "Zeta").put("minDuration", 0.00001) })
        }
        assertEquals(listOf("Alpha"), BrowserPackageFilterPresetCodec.decode(mixed.toString()).map(Preset::name))
    }

    @Test fun selectedNormalProfileOwnsItsPresetsAndTombstonesAreNotFallbacks() {
        val app = RuntimeEnvironment.getApplication()
        val profiles = BrowserProfileRepository(app)
        val regular = BrowserPackageFilterPresetStore(app, DEFAULT_BROWSER_PROFILE_ID)
        val named = checkNotNull(profiles.create("Trabalho"))
        val workspace = BrowserPackageFilterPresetStore(app, named.id)
        val incognito = BrowserPackageFilterPresetStore(app, "private")
        assertNull(incognito.read())
        assertNull(workspace.read())
        assertEquals(Change.SAVED, regular.save("Só padrão", filters()))
        assertTrue(profiles.select(named.id))
        assertNull(regular.read())
        assertEquals(Change.UNAVAILABLE, regular.save("Outro", filters()))
        assertNotNull(workspace.read())
        assertTrue(workspace.read().orEmpty().isEmpty())
        assertEquals(Change.SAVED, workspace.save("Só trabalho", filters()))
        assertEquals(listOf("Só trabalho"), workspace.read()?.map(Preset::name))
        assertTrue(profiles.requestDeletion(named.id))
        assertNull(workspace.read())
        assertEquals(Change.UNAVAILABLE, workspace.remove("Só trabalho"))
        assertEquals(listOf("Só padrão"), regular.read()?.map(Preset::name))
    }

    @Test fun limitDedupAndExplicitRemoveAreProfileLocal() {
        val app = RuntimeEnvironment.getApplication()
        val store = BrowserPackageFilterPresetStore(app, DEFAULT_BROWSER_PROFILE_ID)
        val snapshot = filters()
        repeat(BrowserPackageFilterPresetPolicy.MAX_PRESETS) { index ->
            assertEquals(Change.SAVED, store.save("Filtro $index", snapshot))
        }
        assertEquals(Change.DUPLICATE, store.save("filtro 1", snapshot))
        assertEquals(Change.LIMIT, store.save("Novo filtro", snapshot))
        assertEquals(Change.INVALID, store.remove("não existe"))
        assertEquals(Change.REMOVED, store.remove("Filtro 1"))
        assertEquals(Change.SAVED, store.save("Novo filtro", snapshot))
        val pref = app.getSharedPreferences("reivex.browser_profile_session.default", Context.MODE_PRIVATE)
        assertEquals(1, pref.all.size)
        assertFalse(pref.all.values.single().toString().contains("private.example.test"))
    }
}
