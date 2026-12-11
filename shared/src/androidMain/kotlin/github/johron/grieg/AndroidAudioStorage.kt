package github.johron.grieg

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Android 10+: publish completed downloads using MediaStore, without broad storage access.
 * Older Android: the same public Music directory, with the legacy storage permission.
 * Old private downloads remain playable until their public copy has been verified.
 */
class AndroidAudioStorage(private val context: Context, private val privateRoot: File) : AudioStorage {
    override val location = "Music/grieg"
    private val legacy = FileAudioStorage(privateRoot)
    private val media = ConcurrentHashMap<String, Uri>()
    private val resolver get() = context.contentResolver
    private fun key(accountKey: String, song: Song) = "$accountKey/${storageHash(song.id).take(24)}"
    private fun relativePath(accountKey: String) = "${Environment.DIRECTORY_MUSIC}/grieg/${accountKey.take(12)}/"
    @Suppress("DEPRECATION")
    private fun publicDirectory(accountKey: String) =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "grieg/${accountKey.take(12)}")
    private fun canWriteLegacy() = context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    @Synchronized
    override fun prepare(accountKey: String, songs: List<Song>) {
        if (Build.VERSION.SDK_INT >= 29) scanMedia(accountKey)
        if (Build.VERSION.SDK_INT < 29 && !canWriteLegacy()) return
        // Migration is idempotent. Failed copies leave the private original intact for retry.
        songs.forEach { song ->
            val old = legacy.file(accountKey, song)
            if (old.isFile && old.length() > 0) {
                try {
                    if (publicLocation(accountKey, song) == null) publish(accountKey, song, old)
                    publicLocation(accountKey, song)?.let { location ->
                        val length = if (location.startsWith("content://"))
                            resolver.openAssetFileDescriptor(Uri.parse(location), "r")?.use { it.length }
                        else File(location).length()
                        if (length == old.length()) old.delete()
                    }
                } catch (_: Exception) {
                    // Keep the original playable; a later launch or rescan retries migration.
                }
            }
        }
    }

    /** Rebuilds the content-URI cache and clears our own abandoned pending rows. */
    private fun scanMedia(accountKey: String) {
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val scanned = mutableMapOf<String, Uri>()
        runCatching {
            resolver.delete(collection,
                "${MediaStore.Audio.Media.RELATIVE_PATH} = ? AND ${MediaStore.Audio.Media.IS_PENDING} = 1",
                arrayOf(relativePath(accountKey)))
        }
        resolver.query(collection, arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.SIZE), "${MediaStore.Audio.Media.RELATIVE_PATH} = ? AND ${MediaStore.Audio.Media.IS_PENDING} = 0",
            arrayOf(relativePath(accountKey)), null)?.use { cursor ->
            val id = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val name = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val size = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val pattern = Regex("\\[([0-9a-f]{24})](?: \\(\\d+\\))?\\.[a-z0-9]+$")
            while (cursor.moveToNext()) {
                val hash = pattern.find(cursor.getString(name))?.groupValues?.get(1) ?: continue
                val uri = ContentUris.withAppendedId(collection, cursor.getLong(id))
                // MediaStore can retain a row after a file-manager deletion. Verify that
                // the underlying file still opens before counting it as downloaded.
                val readable = try {
                    resolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                        descriptor.length != 0L && cursor.getLong(size) > 0
                    } == true
                } catch (_: java.io.FileNotFoundException) { false }
                if (readable) scanned["$accountKey/$hash"] = uri
            }
        }
        media.keys.removeAll { it.startsWith("$accountKey/") && it !in scanned }
        media.putAll(scanned)
    }

    private fun publicLocation(accountKey: String, song: Song): String? =
        if (Build.VERSION.SDK_INT >= 29) media[key(accountKey, song)]?.toString()
        else {
            // Public filenames include a stable song hash, so a direct check avoids listing the folder per song.
            File(publicDirectory(accountKey), audioFileName(song))
                .takeIf { it.isFile && it.length() > 0 }?.absolutePath
        }

    override fun find(accountKey: String, song: Song) = publicLocation(accountKey, song) ?: legacy.find(accountKey, song)

    @Synchronized
    override fun publish(accountKey: String, song: Song, source: File) {
        if (Build.VERSION.SDK_INT >= 29) {
            if (!media.containsKey(key(accountKey, song))) runCatching { scanMedia(accountKey) }
            if (publicLocation(accountKey, song) != null) return
            val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, audioFileName(song))
                put(MediaStore.Audio.Media.RELATIVE_PATH, relativePath(accountKey))
                put(MediaStore.Audio.Media.MIME_TYPE, mimeType(song))
                put(MediaStore.Audio.Media.TITLE, song.title)
                put(MediaStore.Audio.Media.ARTIST, song.artist)
                put(MediaStore.Audio.Media.ALBUM, song.album)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = checkNotNull(resolver.insert(collection, values)) { "Could not create a file in Music/grieg." }
            try {
                val descriptor = checkNotNull(resolver.openFileDescriptor(uri, "w"))
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
                    source.inputStream().use { it.copyTo(output) }
                    output.fd.sync()
                }
                resolver.openAssetFileDescriptor(uri, "r")!!.use {
                    check(it.length == source.length()) { "Incomplete copy to Music/grieg." }
                }
                check(resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null) == 1) {
                    "Could not publish audio in Music/grieg."
                }
                media[key(accountKey, song)] = uri
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            check(canWriteLegacy()) { "Allow storage access to save downloads in Music/grieg." }
            val directory = publicDirectory(accountKey).also { check(it.mkdirs() || it.isDirectory) }
            val target = File(directory, audioFileName(song))
            val partial = File(directory, ".${target.name}.part")
            try {
                source.inputStream().use { input ->
                    partial.outputStream().use { output -> input.copyTo(output); output.fd.sync() }
                }
                check(partial.length() == source.length() && partial.renameTo(target)) { "Could not save audio in Music/grieg." }
                MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mimeType(song)), null)
            } finally {
                partial.delete()
            }
        }
    }

    @Synchronized
    override fun delete(accountKey: String, song: Song) {
        val location = publicLocation(accountKey, song)
        if (location != null) {
            if (Build.VERSION.SDK_INT >= 29) {
                resolver.delete(Uri.parse(location), null, null)
                media.remove(key(accountKey, song))
            } else {
                val file = File(location)
                check(!file.exists() || file.delete()) { "Could not delete audio." }
                MediaScannerConnection.scanFile(context, arrayOf(location), null, null)
            }
        }
        legacy.delete(accountKey, song)
    }

    private fun mimeType(song: Song) = when (song.suffix.lowercase()) {
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        "aif", "aiff" -> "audio/aiff"
        "m4a", "alac" -> "audio/mp4"
        else -> song.contentType.takeIf { it.startsWith("audio/") } ?: "audio/${audioExtension(song)}"
    }
}
