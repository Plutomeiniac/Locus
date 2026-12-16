package app.locus.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class AdapterPrefTest {
    @Test fun roundTrips() {
        val m = mapOf("style.gguf" to AdapterPref(true, 0.75f), "b-2.gguf" to AdapterPref(false, 1f))
        assertEquals(m, AdapterPref.decode(AdapterPref.encode(m)))
        assertEquals(emptyMap<String, AdapterPref>(), AdapterPref.decode(null))
        assertEquals(emptyMap<String, AdapterPref>(), AdapterPref.decode(AdapterPref.encode(emptyMap())))
    }

    @Test fun clampsScalesAndSkipsBrokenLines() {
        assertEquals(2f, AdapterPref.clamp(5f))
        assertEquals(0f, AdapterPref.clamp(-1f))
        assertEquals(1f, AdapterPref.clamp(Float.NaN))
        val d = AdapterPref.decode("1\t9.5\ta.gguf\nbad line\n0\tx\tb.gguf\n1\t0.5\t")
        assertEquals(mapOf("a.gguf" to AdapterPref(true, 2f)), d)
    }
}
