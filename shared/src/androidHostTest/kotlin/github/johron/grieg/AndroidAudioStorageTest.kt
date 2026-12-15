package github.johron.grieg

import android.Manifest
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 32, 33], manifest = Config.NONE)
class AndroidAudioStorageTest {
    @Test
    fun rescanFindsPreviousInstallAudioAfterReadPermissionIsGranted() {
        val context = RuntimeEnvironment.getApplication()
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
            else Manifest.permission.READ_EXTERNAL_STORAGE
        val accountKey = storageHash("https://music.example\nuser")
        val song = Song("song-1", "First", "Artist", "Album", 180, "flac")
        val source = File(context.cacheDir, "existing.flac").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
                assertEquals("Music/grieg/${accountKey.take(12)}/", selectionArgs?.single())
                return MatrixCursor(projection!!).apply {
                    // Like scoped MediaStore, hide rows belonging to the previous install
                    // until the new installation has permission to read other apps' audio.
                    if (context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
                        addRow(arrayOf<Any>(42L, audioFileName(song), source.length()))
                    }
                }
            }
            override fun openAssetFile(uri: Uri, mode: String) =
                android.content.res.AssetFileDescriptor(
                    ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY), 0, source.length())
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun insert(uri: Uri, values: ContentValues?): Uri? = error("Must not redownload")
            override fun update(uri: Uri, values: ContentValues?, selection: String?,
                selectionArgs: Array<out String>?) = error("Must not modify recovered files")
            override fun getType(uri: Uri) = "audio/flac"
        }
        provider.attachInfo(context, android.content.pm.ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", provider)
        val storage = AndroidAudioStorage(context, File(context.filesDir, "fresh-install"))
        shadowOf(context).denyPermissions(permission)
        storage.prepare(accountKey, listOf(song))
        assertNull(storage.find(accountKey, song))

        shadowOf(context).grantPermissions(permission)
        storage.prepare(accountKey, listOf(song))
        assertEquals(ContentUris.withAppendedId(collection, 42).toString(), storage.find(accountKey, song))
    }
}
