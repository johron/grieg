package github.johron.grieg

import java.io.File
import java.time.Instant
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Bounded, local diagnostics: no titles, paths, URLs or credentials. Never blocks playback. */
internal object PlaybackTrace {
    private val enabled = System.getProperty("grieg.playback.trace", "true").toBoolean()
    private val file by lazy {
        val home = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
            ?: "${System.getProperty("user.home")}/.local/share"
        File(home, "grieg/playback-${ProcessHandle.current().pid()}.log")
    }
    private val writer by lazy {
        ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(256),
            { task -> Thread(task, "grieg-playback-trace").apply { isDaemon = true } },
            ThreadPoolExecutor.DiscardPolicy())
    }

    fun log(message: String) {
        if (!enabled) return
        val line = "${Instant.now()} $message\n"
        writer.execute {
            runCatching {
                file.parentFile.mkdirs()
                if (file.length() >= 512 * 1024) {
                    val previous = File(file.parentFile, "${file.name}.previous")
                    if (previous.exists()) previous.delete()
                    file.renameTo(previous)
                }
                file.appendText(line)
            }
        }
    }
}
