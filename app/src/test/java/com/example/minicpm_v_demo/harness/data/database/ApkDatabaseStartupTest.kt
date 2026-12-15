package com.example.minicpm_v_demo.harness.data.database

import com.example.minicpm_v_demo.harness.rag.HashEmbeddingModel
import com.example.minicpm_v_demo.harness.rag.VectorIndex
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ApkDatabaseStartupTest {
    private val paths = databaseTestSource()
    private val manifest = DatabaseBundleManifest.parse(paths.manifestFile.readText())
    private val bytes by lazy {
        File(paths.rootDir.parentFile, "app/build/generated/databaseAssets/${ApkDatabaseStartup.ASSET}").readBytes()
    }

    @Test fun packagedProjectionPreservesGrantsCutoffsAndRankedEvidence() {
        val startup = ApkDatabaseStartup.decode(bytes, manifest)
        val full = DatabaseBundleValidator.validate(paths)
        val fast = DatabaseBundleValidator.validate(paths, startup)
        assertEquals(full, fast)
        val original = VectorIndex.load(paths.resolve(manifest.paths.getValue("bge_index")))
        val query = "罗辑与史强"
        val model = HashEmbeddingModel(dimensions = 512)
        assertEquals(original.size, startup.index.size)
        assertEquals(original.semanticIndexId, startup.index.semanticIndexId)
        assertEquals(original.search(query, model, original.size), startup.index.search(query, model, original.size))
    }

    @Test fun cannotReuseProjectionForAnotherManifestOrTruncatedIndex() {
        val changed = manifest.copy(datasetVersion = "another")
        val other = changed.copy(datasetFingerprint = changed.computeFingerprint())
        assertThrows(IllegalArgumentException::class.java) { ApkDatabaseStartup.decode(bytes, other) }
        assertThrows(RuntimeException::class.java) { ApkDatabaseStartup.decode(bytes.copyOf(bytes.size - 1), manifest) }
    }
}
