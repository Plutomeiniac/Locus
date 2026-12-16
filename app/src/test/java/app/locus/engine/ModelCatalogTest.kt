package app.locus.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {
    private val gb = 1_073_741_824L

    @Test fun recommendsQwen3_4bOnMidAndHighEnd() {
        assertEquals("qwen3-4b-2507-q4km", ModelCatalog.recommend(16 * gb).id)
        assertEquals("qwen3-4b-2507-q4km", ModelCatalog.recommend(8 * gb).id)
    }

    @Test fun smallerModelsOnLowRam() {
        assertEquals("qwen3-1.7b-q8", ModelCatalog.recommend(6 * gb).id)
        assertEquals("qwen3.5-0.8b-q8", ModelCatalog.recommend(3 * gb).id)
    }

    @Test fun recommendationAlwaysFits() {
        for (ram in 2..24) {
            val m = ModelCatalog.recommend(ram * gb)
            val fit = ModelCatalog.fit(ram * gb, ModelCatalog.estimateBytes(m.bytes, m.kvBytesPerToken, 4096))
            assertTrue("ram=$ram ${m.id} $fit", fit != Fit.TOO_LARGE)
        }
    }

    @Test fun eightBTooLargeOn6Gb() {
        val m = ModelCatalog.byId("qwen3-8b-q4km")!!
        assertEquals(Fit.TOO_LARGE, ModelCatalog.fit(6 * gb, ModelCatalog.estimateBytes(m.bytes, m.kvBytesPerToken, 8192)))
    }

    @Test fun contextShrinksForTightModels() {
        val m = ModelCatalog.byId("qwen3-4b-2507-q4km")!!
        val big = ModelCatalog.recommendContext(16 * gb, m.bytes, m.kvBytesPerToken)
        val small = ModelCatalog.recommendContext(8 * gb, m.bytes, m.kvBytesPerToken)
        assertTrue("$big > $small", big > small)
        assertTrue(small >= 2048)
    }

    @Test fun catalogIdsUniqueAndFilesAreGguf() {
        assertEquals(ModelCatalog.models.size, ModelCatalog.models.map { it.id }.toSet().size)
        ModelCatalog.models.forEach { assertTrue(it.file.endsWith(".gguf")); assertTrue(HfApi.validRepo(it.repo)); assertTrue(HfApi.validFile(it.file)) }
    }

    @Test fun downloadHostAllowlist() {
        assertTrue(HfApi.isAllowedHost("huggingface.co"))
        assertTrue(HfApi.isAllowedHost("cdn-lfs.hf.co"))
        assertTrue(HfApi.isAllowedHost("cas-bridge.xethub.hf.co"))
        assertTrue(!HfApi.isAllowedHost("evil.com"))
        assertTrue(!HfApi.isAllowedHost("huggingface.co.evil.com"))
        assertTrue(!HfApi.isAllowedHost(null))
    }
}
