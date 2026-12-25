package com.govorun.lite.transfer

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException

/** Android may run full backup in a restricted or already running app process. Never open an activity, start
 * the IME or depend on LiteApp.onCreate here. Both transports get the same single file. */
class SettingsBackupAgent : BackupAgent() {
    private val snapshot get() = File(filesDir, "portable-settings.json")

    override fun onFullBackup(data: FullBackupDataOutput) {
        if (data.transportFlags and (FLAG_DEVICE_TO_DEVICE_TRANSFER or FLAG_CLIENT_SIDE_ENCRYPTION_ENABLED) == 0) return
        val file = snapshot
        try {
            file.writeBytes(SettingsFile.encode(SettingsStores(this).snapshot()))
            fullBackupFile(file, data)
        } finally {
            file.delete()
        }
    }

    override fun onRestoreFile(data: ParcelFileDescriptor, size: Long, destination: File,
                               type: Int, mode: Long, mtime: Long) {
        // Consume one entry from Android's shared pipe. Never extract a restored file to disk.
        val accepted = type == TYPE_FILE && size in 1L..SettingsFile.MAX_BYTES.toLong() &&
            destination.canonicalFile == snapshot.canonicalFile
        val buffer = ByteArray(if (accepted) size.toInt() else 8192)
        ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(data.fileDescriptor)).use { input ->
            var left = size
            while (left > 0) {
                val offset = if (accepted) buffer.size - left.toInt() else 0
                val count = input.read(buffer, offset, minOf(left, buffer.size.toLong()).toInt())
                if (count < 1) throw IOException("Incomplete backup entry")
                left -= count
            }
        }
        if (!accepted) return
        val values = SettingsFile.decode(buffer)
        if (values.isNotEmpty()) SettingsStores(this).restore(values)
    }

    // fullBackupOnly. Never publish a second, key-value backup.
    override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput, newState: ParcelFileDescriptor) = Unit
    override fun onRestore(data: BackupDataInput, appVersionCode: Int, newState: ParcelFileDescriptor) = Unit
}
