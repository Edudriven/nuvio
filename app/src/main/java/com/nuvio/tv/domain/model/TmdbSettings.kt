package com.nuvio.tv.domain.model

data class TmdbSettings(
    val enabled: Boolean = false,
    val modernHomeEnabled: Boolean = false,
    val enrichContinueWatching: Boolean = true,
    // TMDB language preference (ISO-639-1, default English)
    val language: String = "en",
    val apiBaseUrl: String = DEFAULT_API_BASE_URL,
    // Group: Artwork (logo, backdrop)
    val useArtwork: Boolean = true,
    // Group: Basic Info (description, genres, rating)
    val useBasicInfo: Boolean = true,
    // Group: Details (runtime, status, country, language)
    val useDetails: Boolean = true,
    // Group: Credits (cast with photos, director, writer)
    val useCredits: Boolean = true,
    // Group: Production companies
    val useProductions: Boolean = true,
    // Group: Networks (logo)
    val useNetworks: Boolean = true,
    // Group: Episodes (episode titles, overviews, thumbnails)
    val useEpisodes: Boolean = true,
    val useSeasonPosters: Boolean = false,
    // Group: Trailers (TMDB trailer candidates merged into detail metadata)
    val useTrailers: Boolean = true,
    // Group: Recommendations (more like this)
    val useMoreLikeThis: Boolean = true,
    // Group: Collections
    val useCollections: Boolean = true
) {
    companion object {
        const val DEFAULT_API_BASE_URL = "https://api.tmdb.org/3/"
        const val OFFICIAL_API_BASE_URL = "https://api.themoviedb.org/3/"

        fun normalizeApiBaseUrl(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isBlank()) return DEFAULT_API_BASE_URL
            val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                trimmed
            } else {
                "https://$trimmed"
            }
            val clean = withScheme.trimEnd('/')
            return if (clean.endsWith("/3")) "$clean/" else "$clean/3/"
        }
    }
}
