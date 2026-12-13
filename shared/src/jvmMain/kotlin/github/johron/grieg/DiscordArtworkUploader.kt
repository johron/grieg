package github.johron.grieg

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.HttpURLConnection
import java.util.UUID
import java.awt.image.BufferedImage
import javax.imageio.ImageIO

internal suspend fun uploadDiscordArtwork(
    localUri: String
): String? = withContext(Dispatchers.IO) {
    val file = File(URI(localUri))

    if (!file.isFile) return@withContext null

    val original = ImageIO.read(file)
        ?: return@withContext null

    val scale = minOf(
        1.0,
        512.0 / maxOf(original.width, original.height)
    )

    val image = BufferedImage(
        (original.width * scale).toInt().coerceAtLeast(1),
        (original.height * scale).toInt().coerceAtLeast(1),
        BufferedImage.TYPE_INT_RGB
    )

    val graphics = image.createGraphics()

    try {
        graphics.drawImage(
            original,
            0,
            0,
            image.width,
            image.height,
            null
        )
    } finally {
        graphics.dispose()
    }

    val bytes = ByteArrayOutputStream().use {
        check(ImageIO.write(image, "jpg", it)) {
            "JPEG encoding failed"
        }
        it.toByteArray()
    }

    val boundary = UUID.randomUUID().toString()

    val connection = URI(
        "https://covers.sonorahq.org/upload"
    ).toURL().openConnection() as HttpURLConnection

    try {
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.connectTimeout = 10000
        connection.readTimeout = 30000
        connection.instanceFollowRedirects = false

        connection.setRequestProperty(
            "Content-Type",
            "multipart/form-data; boundary=$boundary"
        )

        connection.setRequestProperty(
            "Accept",
            "application/json"
        )

        connection.outputStream.use { output ->
            output.write(
                (
                        "--$boundary\r\n" +
                                "Content-Disposition: form-data; " +
                                "name=\"file\"; " +
                                "filename=\"cover.jpg\"\r\n" +
                                "Content-Type: image/jpeg\r\n\r\n"
                        ).toByteArray()
            )

            output.write(bytes)

            output.write(
                "\r\n--$boundary--\r\n".toByteArray()
            )
        }

        val status = connection.responseCode

        if (status !in 200..299) {
            connection.errorStream?.close()
            return@withContext null
        }

        val response = connection.inputStream
            .bufferedReader()
            .use { it.readText() }

        val result = Json.parseToJsonElement(response)
            .jsonObject

        if (result["success"]?.jsonPrimitive?.booleanOrNull != true) {
            return@withContext null
        }

        val url = result["files"]
            ?.jsonArray
            ?.firstOrNull()
            ?.jsonObject
            ?.get("url")
            ?.jsonPrimitive
            ?.contentOrNull
            ?.takeIf {
                runCatching {
                    val uri = URI(it)
                    uri.scheme == "https" &&
                            uri.host == "covers.sonorahq.org" &&
                            uri.userInfo == null
                }.getOrDefault(false)
            }

        url

    } finally {
        connection.disconnect()
    }
}
