package com.example.minicpm_v_demo.harness.data.database

import com.example.minicpm_v_demo.harness.rag.IndexedChunk
import com.example.minicpm_v_demo.harness.rag.RagChunk
import com.example.minicpm_v_demo.harness.rag.SimpleJsonParser
import com.example.minicpm_v_demo.harness.rag.VectorIndex
import com.example.minicpm_v_demo.harness.rag.asJsonObject
import com.example.minicpm_v_demo.harness.rag.stringValue
import java.nio.ByteBuffer

/** Only read from the signed APK. Never trust a cache or an installed file as a build-time audit. */
internal class ApkDatabaseStartup private constructor(
    val manifest: DatabaseBundleManifest,
    val candidates: Map<String, Any?>,
    val sourceLineCounts: Map<String, Int>,
    val index: VectorIndex,
) {
    companion object {
        const val ASSET = "database_startup_v1.bin"

        // Binary layout is written by prepare_database_bundle.startup_asset after export checks.
        fun decode(bytes: ByteArray, manifest: DatabaseBundleManifest): ApkDatabaseStartup {
            val buffer = ByteBuffer.wrap(bytes)
            fun string(): String {
                val length = buffer.int
                require(length in 0..buffer.remaining()) { "Invalid startup string" }
                val text = String(bytes, buffer.position(), length, Charsets.UTF_8)
                buffer.position(buffer.position() + length)
                return text
            }
            require(buffer.int == 0x52414731) { "Invalid startup format" }
            val header = SimpleJsonParser(string()).parse().asJsonObject("startup")
            require(header.stringValue("fingerprint") == manifest.datasetFingerprint &&
                manifest.computeFingerprint() == manifest.datasetFingerprint) { "Stale startup asset" }
            val counts = header["source_lines"].asJsonObject("source lines").mapValues { (_, n) ->
                (n as Double).toInt().also { require(it > 0) }
            }
            val db = manifest.paths.getValue("v2_database")
            val hash = manifest.files.getValue(db)
            val count = buffer.int
            require(count in 1..(buffer.remaining() / (512 * 8)))
            val seen = mutableSetOf<String>()
            val items = List(count) {
                val id = string()
                val claim = string()
                val text = string()
                val start = buffer.int
                val end = buffer.int
                require(seen.add(id) && start > 0 && end >= start)
                val embedding = DoubleArray(512)
                buffer.asDoubleBuffer().get(embedding)
                buffer.position(buffer.position() + 512 * 8)
                val metadata = mapOf(
                    "dataset_id" to manifest.datasetId, "dataset_version" to manifest.datasetVersion,
                    "claim_id" to claim, "parent_claim_id" to claim, "evidence_id" to id,
                    "record_kind" to "scene_candidate", "authorization_required" to "true",
                    "source_database_sha256" to hash,
                )
                IndexedChunk(RagChunk(id, text, "database/$db", start, end, metadata), embedding)
            }
            require(!buffer.hasRemaining()) { "Trailing startup bytes" }
            val index = VectorIndex(items, "1.1", semanticIndexId = header.stringValue("semantic_index_id"))
            return ApkDatabaseStartup(manifest, header["candidates"].asJsonObject("candidates"), counts, index)
        }
    }
}
