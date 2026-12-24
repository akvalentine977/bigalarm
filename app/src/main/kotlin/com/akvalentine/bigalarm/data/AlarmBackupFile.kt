package com.akvalentine.bigalarm.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The export file: [FILE_NAME] in [directory], which the app passes as its own external files
 * directory (`Context.getExternalFilesDir(null)`, no permission needed) and tests as a temporary
 * one. A write goes to a temporary file in the same directory and is then renamed over the old
 * file, so a reader sees either the previous backup or the new one, never half of one.
 *
 * Every method throws [IOException] when there is no directory or the disk refuses; the screens
 * turn that into a message.
 */
class AlarmBackupFile(private val directory: () -> File?) {

    private fun dir(): File = directory() ?: throw IOException("the watch's storage is not available")

    /** Replaces the file with [text], as UTF-8. */
    fun write(text: String) {
        val dir = dir()
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create ${dir.name}")
        val temp = File.createTempFile("bigalarm-alarms", ".tmp", dir)
        try {
            FileOutputStream(temp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            Files.move(temp.toPath(), File(dir, FILE_NAME).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
    }

    /** The file's text, or null if there is none. A file over [MAX_BYTES] is not read. */
    fun read(): String? {
        val file = File(dir(), FILE_NAME)
        if (!file.exists()) return null
        if (file.length() > MAX_BYTES) throw IOException("the file is too large to be a backup (${file.length()} bytes)")
        return file.readText(Charsets.UTF_8)
    }

    companion object {
        const val FILE_NAME = "bigalarm-alarms.json"

        /** Far above any real backup (a few hundred bytes per alarm). */
        const val MAX_BYTES = 1_000_000L
    }
}
