import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

dependencies {
    implementation(project(":shared"))

    implementation(libs.compose.ui)
    implementation(libs.kotlinx.coroutinesSwing)
    implementation(libs.jna)
    testImplementation(libs.kotlin.test)

    implementation(libs.compose.uiToolingPreview)
}

compose.desktop {
    application {
        mainClass = "github.johron.grieg.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Deb)
            modules("java.net.http", "jdk.unsupported")
            packageName = "github.johron.grieg"
            packageVersion = "1.1.0"
            linux {
                iconFile.set(project.file("src/main/resources/grieg.png"))
            }
        }

        buildTypes.release.proguard {
            isEnabled.set(false)
        }
    }
}

tasks.register("registerDesktopIcon") {
    group = "application"
    description = "Register the development launcher and icon for Linux desktop panels."
    val iconSource = project.file("src/main/resources/grieg.png")
    val repositoryDirectory = rootProject.projectDir.absolutePath
    val gradleWrapper = rootProject.file("gradlew").absolutePath
    doLast {
        check(System.getProperty("os.name").startsWith("Linux")) { "This task is for Linux desktops." }
        val dataHome = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }?.let(::File)
            ?: File(System.getProperty("user.home"), ".local/share")
        val icon = File(dataHome, "icons/hicolor/512x512/apps/grieg.png")
        icon.parentFile.mkdirs()
        iconSource.copyTo(icon, overwrite = true)
        val launcher = File(dataHome, "applications/github.johron.grieg.desktop")
        launcher.parentFile.mkdirs()
        // Desktop Exec uses its own quoting rules, not shell quoting.
        fun execQuote(value: String) = "\"" + value.replace("\\", "\\\\")
            .replace("\"", "\\\"").replace("`", "\\`").replace("$", "\\$")
            .replace("%", "%%") + "\""
        launcher.writeText("""
            [Desktop Entry]
            Name=Grieg
            Comment=A modern Subsonic music player (development)
            Exec=${execQuote(gradleWrapper)} -p ${execQuote(repositoryDirectory)} :desktopApp:run
            Icon=grieg
            StartupWMClass=github.johron.grieg
            Terminal=false
            Type=Application
            Categories=AudioVideo;Audio;Player;
        """.trimIndent() + "\n")
        logger.lifecycle("Registered ${launcher.absolutePath}")
        logger.lifecycle("Your panel may need restarting to refresh its desktop-entry cache.")
    }
}
