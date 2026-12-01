// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** One bounded component of the personal language model. Writes atomically replace the previous value. */
interface PersonalStorage {
    @Throws(IOException::class) fun read(maxBytes: Int): ByteArray?
    @Throws(IOException::class) fun write(bytes: ByteArray)
    @Throws(IOException::class) fun clear()

    companion object {
        @JvmStatic
        fun file(file: File): PersonalStorage = object : PersonalStorage {
            override fun read(maxBytes: Int): ByteArray? {
                if (!file.exists()) return null
                if (file.length() > maxBytes) throw IOException("Personal dictionary size bound")
                return Files.readAllBytes(file.toPath())
            }

            override fun write(bytes: ByteArray) {
                val directory = file.absoluteFile.parentFile!!
                if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create personal dictionary directory")
                val temporary = File.createTempFile("personal-", ".tmp", directory)
                try {
                    FileOutputStream(temporary).use {
                        it.write(bytes)
                        it.fd.sync()
                    }
                    Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    temporary.delete()
                }
            }

            override fun clear() {
                Files.deleteIfExists(file.toPath())
            }
        }
    }
}
