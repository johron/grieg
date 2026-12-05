package github.johron.grieg

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform
