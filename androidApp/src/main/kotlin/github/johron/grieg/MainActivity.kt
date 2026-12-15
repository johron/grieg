package github.johron.grieg

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast

class MainActivity : ComponentActivity() {
    private val downloadPermission: String
        get() = when {
            Build.VERSION.SDK_INT >= 33 -> Manifest.permission.READ_MEDIA_AUDIO
            Build.VERSION.SDK_INT >= 29 -> Manifest.permission.READ_EXTERNAL_STORAGE
            else -> Manifest.permission.WRITE_EXTERNAL_STORAGE
        }

    private val storagePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            AndroidMusic.controller(applicationContext).reloadDownloads()
        } else {
            Toast.makeText(this,
                "Allow music and audio access in Android app settings to recover existing downloads.",
                Toast.LENGTH_LONG).show()
        }
    }

    private fun rescanDownloads() {
        if (checkSelfPermission(downloadPermission) == PackageManager.PERMISSION_GRANTED) {
            AndroidMusic.controller(applicationContext).reloadDownloads()
        } else {
            storagePermission.launch(downloadPermission)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT <= 28 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }

        setContent {
            App(AndroidMusic.controller(applicationContext), onRescanDownloads = ::rescanDownloads)
        }
    }
}
