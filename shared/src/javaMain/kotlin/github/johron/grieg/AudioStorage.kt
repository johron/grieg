package github.johron.grieg

import java.io.File
import java.security.MessageDigest

/** Metadata stays private; audio can live in platform-managed, user-visible storage. */
interface AudioStorage {
    val location: String
    fun prepare(accountKey: String, songs: List<Song>) {}
    fun find(accountKey: String, song: Song): String?
    fun publish(accountKey: String, song: Song, source: File)
    fun delete(accountKey: String, song: Song)
}

class FileAudioStorage(private val root: File) : AudioStorage {
    override val location get() = root.absolutePath
    fun file(accountKey: String, song: Song) = File(root, "$accountKey/music/${storageHash(song.id)}.${audioExtension(song)}")
    override fun find(accountKey: String, song: Song) = file(accountKey, song).takeIf { it.isFile && it.length() > 0 }?.absolutePath
    override fun publish(accountKey: String, song: Song, source: File) {
        val target = file(accountKey, song)
        requireNotNull(target.parentFile).mkdirs()
        check(source.renameTo(target)) { "Could not save audio. Check available disk space." }
    }
    override fun delete(accountKey: String, song: Song) {
        val file = file(accountKey, song)
        check(!file.exists() || file.delete()) { "Could not delete local audio." }
    }
}

fun storageHash(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).let { bytes ->
        val hex = "0123456789abcdef"
        buildString(bytes.size * 2) {
            bytes.forEach { byte ->
                val value = byte.toInt() and 0xff
                append(hex[value ushr 4])
                append(hex[value and 0xf])
            }
        }
    }

fun audioExtension(song: Song) = song.suffix.lowercase().takeIf { it.matches(Regex("[a-z0-9]{1,8}")) } ?: "audio"
fun audioFileName(song: Song) = "${safeAudioName(song.artist)} - ${safeAudioName(song.title)} [${storageHash(song.id).take(24)}].${audioExtension(song)}"
fun safeAudioName(value: String) = value.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trim('.').take(70).ifBlank { "Unknown" }
