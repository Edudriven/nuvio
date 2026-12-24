package com.nuvio.tv.core.cast

import kotlinx.serialization.Serializable
import java.security.MessageDigest

@Serializable
data class CastPlayRequest(
    val streamUrl: String? = null,
    val title: String = "",
    val streamName: String? = null,
    val year: String? = null,
    val headers: Map<String, String>? = null,
    val contentId: String? = null,
    val contentType: String? = null,
    val contentName: String? = null,
    val poster: String? = null,
    val backdrop: String? = null,
    val logo: String? = null,
    val videoId: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val bingeGroup: String? = null,
    val filename: String? = null,
    val videoSize: Long? = null,
    val addonName: String? = null,
    val addonLogo: String? = null,
    val streamDescription: String? = null,
    val infoHash: String? = null,
    val fileIdx: Int? = null,
    val sources: List<String>? = null,
    val positionMs: Long = 0L,
    val profileId: Int? = null,
)

@Serializable
data class CastControlRequest(
    val action: String,
    val positionMs: Long? = null,
    val deltaMs: Long? = null,
)

@Serializable
data class CastStatusResponse(
    val deviceName: String,
    val isActive: Boolean = false,
    val isPlaying: Boolean = false,
    val title: String = "",
    val subtitle: String? = null,
    val poster: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val contentId: String? = null,
    val contentType: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
)

internal fun castAccountHash(userId: String?): String? {
    val normalized = userId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
    return digest.take(8).joinToString("") { byte -> "%02x".format(byte) }
}
