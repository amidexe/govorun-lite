// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import ru.govorun.swipecore.PersonalStorage
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The IME's private word counts, continuations and correction feedback share one transactional store. */
internal class KeyboardPersonalModel(files: File, noBackup: File) : java.io.Closeable {
    private val path = File(noBackup, "keyboard-personal-model.db")
    private val legacyFiles = mapOf(
        RUSSIAN to File(files, "personal-russian-words.dat"),
        ENGLISH to File(files, "personal-english-words.dat"),
        CONTINUATIONS to File(noBackup, "personal-russian-continuations.dat"),
        FEEDBACK to File(noBackup, "personal-typed-evidence.dat"),
        LEGACY_RUSSIAN to File(noBackup, "personal-russian-words.dat"),
    )
    private val db: SQLiteDatabase by lazy { open() }
    private val key: SecretKey by lazy {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        keys.getKey(KEY_ALIAS, null) as? SecretKey ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    override fun close() = db.close()

    fun <T> transaction(action: () -> T): T = guarded {
        db.beginTransaction()
        try { action().also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }

    fun section(name: String): PersonalStorage {
        require(name in SECTIONS)
        return object : PersonalStorage {
            override fun read(maxBytes: Int): ByteArray? = guarded { read(db, name, maxBytes) }
            override fun write(bytes: ByteArray) = guarded { put(db, name, bytes) }
            override fun clear() = guarded { db.delete("model", "name=?", arrayOf(name)); Unit }
        }
    }

    private fun open(): SQLiteDatabase {
        // Keep a corrupt store intact so opening it can never silently discard the user's model.
        val opened = SQLiteDatabase.openOrCreateDatabase(path.path, null) { throw SQLiteDatabaseCorruptException("Personal dictionary unavailable") }
        try {
            opened.execSQL("CREATE TABLE IF NOT EXISTS model (name TEXT PRIMARY KEY NOT NULL, value BLOB NOT NULL)")
            if (opened.version == 0) migrate(opened)
            if (opened.version != 1) throw IOException("Unsupported personal dictionary version")
            // A previous process may have stopped after committing the migration.
            for ((name, file) in legacyFiles) {
                if (file.exists() && file.length() <= LIMIT) {
                    val saved = read(opened, name, LIMIT)
                    if (saved != null && saved.contentEquals(file.readBytes())) java.nio.file.Files.deleteIfExists(file.toPath())
                }
            }
            return opened
        } catch (e: Exception) {
            opened.close()
            throw e
        }
    }

    private fun migrate(database: SQLiteDatabase) {
        database.beginTransaction()
        try {
            if (database.version == 0) {
                for ((name, file) in legacyFiles) {
                    if (!file.exists()) continue
                    if (file.length() > LIMIT) throw IOException("Personal dictionary exceeds migration size bound")
                    val bytes = file.readBytes()
                    put(database, name, bytes)
                    if (!bytes.contentEquals(read(database, name, LIMIT))) throw IOException("Personal dictionary migration verification failed")
                    if (name == LEGACY_RUSSIAN && !legacyFiles.getValue(RUSSIAN).exists()) put(database, RUSSIAN, bytes)
                }
                database.version = 1
            }
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
    }

    private fun read(database: SQLiteDatabase, name: String, maxBytes: Int): ByteArray? =
        database.rawQuery("SELECT length(value), value FROM model WHERE name=?", arrayOf(name)).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            if (cursor.getLong(0) !in OVERHEAD.toLong()..maxBytes.toLong() + OVERHEAD)
                throw IOException("Invalid personal dictionary length")
            val packed = cursor.getBlob(1)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, packed, 0, IV_BYTES))
            cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
            cipher.doFinal(packed, IV_BYTES, packed.size - IV_BYTES)
        }

    private fun put(database: SQLiteDatabase, name: String, bytes: ByteArray) {
        if (bytes.size > LIMIT) throw IOException("Personal dictionary size bound")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        if (iv.size != IV_BYTES) throw IOException("Invalid personal dictionary nonce length")
        database.replaceOrThrow("model", null, ContentValues(2).apply {
            put("name", name)
            put("value", iv + cipher.doFinal(bytes))
        })
    }

    fun clear() = guarded {
        db.delete("model", null, null)
        Unit
    }

    private inline fun <T> guarded(action: () -> T): T = try { action() }
        catch (e: GeneralSecurityException) { throw IOException("Personal dictionary key unavailable", e) }
        catch (e: java.security.ProviderException) { throw IOException("Personal dictionary key unavailable", e) }
        catch (e: SQLiteException) { throw IOException("Personal dictionary unavailable", e) }

    companion object {
        const val RUSSIAN = "words.ru"
        const val ENGLISH = "words.en"
        const val CONTINUATIONS = "continuations"
        const val HIDDEN_CONTINUATIONS = "continuations.hidden"
        const val LITERALS_RU = "literals.ru"
        const val LITERALS_EN = "literals.en"
        const val FEEDBACK = "corrections"
        private const val LEGACY_RUSSIAN = "legacy.words.ru"
        private const val KEY_ALIAS = "govorun_keyboard_personal_model_v1"
        const val LIMIT = 2_000_000
        private const val IV_BYTES = 12
        private const val OVERHEAD = IV_BYTES + 16
        private val SECTIONS = setOf(RUSSIAN, ENGLISH, CONTINUATIONS, FEEDBACK, HIDDEN_CONTINUATIONS, LITERALS_RU, LITERALS_EN)
    }
}
