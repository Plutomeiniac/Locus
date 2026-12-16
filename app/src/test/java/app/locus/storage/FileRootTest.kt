package app.locus.storage

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileRootTest {
    @Test fun insideChecksArePathSegmentAware() {
        val root = File("/storage/emulated/0/Docs")
        assertTrue(SafFs.isInside(File("/storage/emulated/0/Docs"), root))
        assertTrue(SafFs.isInside(File("/storage/emulated/0/Docs/a/b.txt"), root))
        assertFalse(SafFs.isInside(File("/storage/emulated/0/Docs2/x"), root))   // sibling with shared prefix
        assertFalse(SafFs.isInside(File("/storage/emulated/0"), root))
    }
}
