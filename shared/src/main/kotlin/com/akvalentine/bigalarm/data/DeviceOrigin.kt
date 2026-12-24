package com.akvalentine.bigalarm.data

import android.content.Context
import com.akvalentine.bigalarm.core.AlarmIdentity
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * This install's origin id: a random UUID that marks the changes made here (the `origin` of an
 * alarm's identity and of a tombstone). It is not a transport or node id and says nothing about
 * the device.
 *
 * Kept in the file [FILE_NAME] in [directory], which the app passes as `Context.noBackupFilesDir`:
 * that directory survives an app update like the rest of the app's data, but Android leaves it out
 * of backup and restore and of device-to-device transfer, so a restored or copied install makes its
 * own id instead of passing itself off as this one. The id is made the first time [id] is asked
 * for, written to a temporary file that is then renamed into place, and read back ever after.
 */
class DeviceOrigin(private val directory: () -> File) {

    @Volatile
    private var known: String? = null

    /** This install's id; made and stored on first use. Throws [IOException] if it cannot be stored. */
    fun id(): String = known ?: synchronized(this) { known ?: readOrCreate().also { known = it } }

    private fun readOrCreate(): String {
        val dir = directory()
        val file = File(dir, FILE_NAME)
        if (file.isFile) {
            val stored = file.readText(Charsets.UTF_8).trim()
            // A file that does not hold a uuid cannot be anyone's id; it is replaced.
            if (AlarmIdentity.isUuid(stored)) return stored
        }
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create ${dir.name}")
        val made = UUID.randomUUID().toString()
        val temp = File.createTempFile(FILE_NAME, ".tmp", dir)
        try {
            FileOutputStream(temp).use { out ->
                out.write(made.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
        return made
    }

    companion object {
        const val FILE_NAME = "bigalarm-origin"

        private var shared: DeviceOrigin? = null

        /** The app's one instance, so everything in the process reads the same id, even the first time. */
        @Synchronized
        fun of(context: Context): DeviceOrigin {
            val app = context.applicationContext
            return shared ?: DeviceOrigin { app.noBackupFilesDir }.also { shared = it }
        }
    }
}
