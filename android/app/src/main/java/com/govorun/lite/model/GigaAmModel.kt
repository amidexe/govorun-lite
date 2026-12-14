package com.govorun.lite.model

import android.content.Context
import java.io.File
import java.io.RandomAccessFile

/** Offline GigaAM v4 RNN-T, with an INT8 encoder and a formatted RU/EN head. */
object GigaAmModel {
    const val ENCODER = "encoder.int8.onnx"
    const val DECODER = "decoder.onnx"
    const val DECODER_DEV = "decoder.dev.onnx"
    const val TOKENS = "tokens.txt"
    private const val ASSETS_SUBDIR = "models/gigaam-v4"

    data class ModelFile(val name: String, val sizeBytes: Long)

    val FILES = listOf(
        ModelFile(ENCODER, 242_986_632L),
        ModelFile(DECODER, 6_417_298L),
        ModelFile(TOKENS, 5_961L),
    )
    // Optional alternative decoder (GigaAM-Dev); shares encoder and tokenizer.
    private val DEV_DECODER = ModelFile(DECODER_DEV, 6_417_310L)
    val TOTAL_BYTES = FILES.sumOf { it.sizeBytes }

    fun modelDir(context: Context) = File(context.filesDir, "models/gigaam-v4-e2e-rnnt")

    fun isInstalled(context: Context) = FILES.all { file ->
        File(modelDir(context), file.name).length() == file.sizeBytes
    }

    fun isDevDecoderInstalled(context: Context): Boolean {
        val file = File(modelDir(context), DEV_DECODER.name)
        return file.length() == DEV_DECODER.sizeBytes
    }

    private fun hasDevDecoderAsset(context: Context): Boolean = runCatching {
        context.assets.list(ASSETS_SUBDIR)?.contains(DECODER_DEV) == true
    }.getOrDefault(false)

    @Synchronized
    fun ensureInstalled(context: Context) {
        val dir = modelDir(context)
        val devAsset = hasDevDecoderAsset(context)
        if (!isInstalled(context) || (devAsset && !isDevDecoderInstalled(context))) {
            check(dir.isDirectory || dir.mkdirs()) { "Cannot create model directory" }
            RandomAccessFile(File(dir, ".install.lock"), "rw").use { lock ->
                lock.channel.lock().use {
                    if (!isInstalled(context)) installMissing(context, dir, FILES)
                    if (devAsset && !isDevDecoderInstalled(context)) {
                        installMissing(context, dir, listOf(DEV_DECODER))
                    }
                }
            }
        }
        // Only the app-owned model cache is obsolete. Personal dictionaries live elsewhere.
        val previous = File(dir.parentFile, "gigaam-v3-e2e-rnnt")
        if (previous.isDirectory) {
            for (part in listOf("encoder_int8.onnx", "decoder.onnx", "joint.onnx", "tokens.txt")) {
                File(previous, "gigaam_v3_e2e_rnnt_$part").delete()
            }
            previous.delete()
        }
    }

    private fun installMissing(context: Context, dir: File, files: List<ModelFile>) {
        for (file in files) {
            val target = File(dir, file.name)
            if (target.length() == file.sizeBytes) continue
            val temporary = File(dir, file.name + ".partial")
            try {
                context.assets.open("$ASSETS_SUBDIR/${file.name}").use { input ->
                    temporary.outputStream().use { output -> input.copyTo(output) }
                }
                check(temporary.length() == file.sizeBytes && temporary.renameTo(target)) {
                    "Incomplete bundled model: ${file.name}"
                }
            } finally {
                temporary.delete()
            }
        }
    }
}
