package github.johron.grieg

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/** Exposes cached covers to the car host without exposing library files or credentials. */
class CarArtworkProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "image/*"
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r" || uri.pathSegments.size != 1) throw FileNotFoundException()
        val app = context ?: throw FileNotFoundException()
        val artwork = uri.lastPathSegment?.let(AndroidMusic::cachedArtwork)
            ?.let(Uri::parse) ?: throw FileNotFoundException()
        if (artwork.scheme != "file") throw FileNotFoundException()
        val file = File(artwork.path ?: throw FileNotFoundException()).canonicalFile
        val root = File(app.filesDir, "music").canonicalFile
        if (!file.toPath().startsWith(root.toPath()) || !file.isFile) throw FileNotFoundException()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
}
