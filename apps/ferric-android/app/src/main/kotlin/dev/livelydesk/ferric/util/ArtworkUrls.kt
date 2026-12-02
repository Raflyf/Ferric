package dev.livelydesk.ferric.util

/**
 * Picks the smallest crisp square artwork bucket for Google-hosted covers so small thumbnails stay
 * light while large surfaces (Full Player, Share Studio, Poster, Detail headers) get HD pixels.
 */
object ArtworkUrls {
    private val BUCKETS = intArrayOf(120, 226, 360, 544, 800, 1200)
    private val GOOGLE_HOSTS = listOf("lh3.googleusercontent.com", "yt3.googleusercontent.com", "yt3.ggpht.com")
    private val YTIMG_HOSTS = listOf("i.ytimg.com", "i9.ytimg.com")

    fun forTarget(url: String?, targetPx: Int): String? {
        if (url.isNullOrBlank()) return url
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return url
        val hostStart = schemeEnd + 3
        val hostEnd = url.indexOf('/', hostStart).let { if (it < 0) url.length else it }
        val host = url.substring(hostStart, hostEnd).lowercase()
        if (YTIMG_HOSTS.any { host == it }) {
            if (targetPx >= 240) {
                val noQuery = url.substringBefore('?')
                if (noQuery.endsWith("/mqdefault.jpg")) {
                    return noQuery.removeSuffix("mqdefault.jpg") + "hqdefault.jpg"
                }
            }
            return url
        }
        if (GOOGLE_HOSTS.none { host == it } && !host.endsWith(".googleusercontent.com") && !host.endsWith(".ggpht.com")) {
            return url
        }
        val noQuery = url.substringBefore('?')
        val lastSlash = noQuery.lastIndexOf('/')
        val eq = noQuery.indexOf('=', lastSlash.coerceAtLeast(0))
        val base = if (eq >= 0) noQuery.substring(0, eq) else noQuery
        val bucket = BUCKETS.firstOrNull { it >= targetPx } ?: BUCKETS.last()
        return "$base=w$bucket-h$bucket-l90-rj"
    }
}
