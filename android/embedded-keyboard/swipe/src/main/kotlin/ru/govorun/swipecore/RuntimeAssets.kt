// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

import android.content.Context
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale

/** Verified, atomic extraction into private application storage. Call on the model worker. */
object RuntimeAssets {
    private const val MODEL = "725242bab5d14345e96ff214e8de2bfbc1f962c232d320df9c24cb82ffd1fbaf"
    private const val DICTIONARY = "1039198a45ca1a7a74ddd8959172f637a04644a7ddb555778867857606bc91f2"
    private const val ENGLISH_DICTIONARY = "c3d830c461fa9d205d588eba3cb75fcdff530ff3e9f2592cade726813fb81936"
    private val sha256 = Regex("[0-9a-f]{64}")

    private fun digest(path: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        DigestInputStream(path.inputStream(), md).use {
            val buffer = ByteArray(65536)
            while (it.read(buffer) != -1) { /* Consume the entire file. */ }
        }
        return md.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
    }

    @JvmStatic @Throws(IOException::class, JSONException::class)
    fun install(context: Context): File = install(context, "swipe-ru", GestureInput.ALPHABET, DICTIONARY)

    @JvmStatic @Throws(IOException::class, JSONException::class)
    fun installEnglish(context: Context): File =
        install(context, "swipe-en", GestureInput.ENGLISH_ALPHABET, ENGLISH_DICTIONARY)

    private fun install(context: Context, folder: String, alphabet: String, dictionary: String): File {
        val manifest = context.assets.open("$folder/manifest.json").use { input ->
            val buffer = ByteArray(4096)
            val bytes = ByteArrayOutputStream()
            while (true) {
                val n = input.read(buffer)
                if (n == -1) break
                if (bytes.size() + n > 65536) throw IOException("Asset manifest size")
                bytes.write(buffer, 0, n)
            }
            JSONObject(bytes.toString(Charsets.UTF_8.name()))
        }
        if (manifest.getInt("version") != 1 || manifest.getString("source_model_sha256") != MODEL ||
            manifest.getString("source_dictionary_sha256") != dictionary || manifest.getString("alphabet") != alphabet) {
            throw IOException("Unrecognized swipe assets: $folder")
        }
        // The previous Russian installation already contains the shared encoder at this path.
        val root = File(context.noBackupFilesDir, "swipe-ru-" + MODEL.take(12))
        val directory = if (folder == "swipe-ru") root else File(root, folder)
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) throw IOException("Cannot create model directory")
        val entries = manifest.getJSONObject("files")
        val names = mutableListOf("model_fp32.pte", "beam.dat", "words.dat")
        names += listOf("context.dat", "spelling.dat", "context-neural.dat").filter(entries::has)
        for (name in names) {
            val entry = entries.getJSONObject(name)
            val size = entry.getLong("bytes")
            val hash = entry.getString("sha256")
            if (size !in 1L..256L * 1024 * 1024 || !sha256.matches(hash)) throw IOException("Invalid asset entry")
            val isModel = name == "model_fp32.pte"
            val asset = if (isModel) "swipe-ru/$name" else "$folder/$name"
            if (entry.optString("asset", "$folder/$name") != asset || (isModel && hash != MODEL)) {
                throw IOException("Unexpected swipe asset: $asset")
            }
            val target = File(if (isModel) root else directory, name)
            if (target.isFile && target.length() == size && digest(target) == hash) continue
            val temporary = File.createTempFile(name, ".tmp", target.parentFile)
            try {
                context.assets.open(asset).use { input ->
                    FileOutputStream(temporary).use { output ->
                        val buffer = ByteArray(65536)
                        var total = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n == -1) break
                            total += n
                            if (total > size) throw IOException("Oversized asset")
                            output.write(buffer, 0, n)
                        }
                        output.fd.sync()
                    }
                }
                if (temporary.length() != size || digest(temporary) != hash) throw IOException("Asset checksum mismatch")
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                temporary.delete()
            }
        }
        // Only extracted assets from the retired English encoder live here. Personal data is stored elsewhere.
        val retired = File(context.noBackupFilesDir, "swipe-en-9c274ad7f5c7")
        if (retired.isDirectory) {
            for (name in listOf("model_fp32.pte", "beam.dat", "words.dat")) File(retired, name).delete()
            retired.delete()
        }
        return root
    }
}
