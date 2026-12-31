package com.mobulum.jellite.data.api

import com.mobulum.jellite.security.MtlsHandshakeProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.cert.CertPathValidatorException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

enum class MtlsErrorReason {
    CLIENT_CERT_REQUIRED,
    CLIENT_CERT_REJECTED,
}

class MtlsRequiredException(
    val reason: MtlsErrorReason,
    val httpCode: Int?,
    val serverHeader: String?,
    val tlsCertRequested: Boolean,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

data class ServerPublicInfo(
    val id: String,
    val serverName: String,
    val version: String,
    val productName: String,
)

data class AuthResult(
    val userId: String,
    val username: String,
    val accessToken: String,
    val serverId: String,
)

data class RemotePlaylist(
    val id: String,
    val name: String,
    val trackCount: Int,
    val coverItemId: String?,
)

data class RemoteTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val container: String?,
    val hasCover: Boolean,
    val isAudio: Boolean = true,
)

/**
 * Minimal Jellyfin / Jellite REST client (OkHttp + org.json).
 * Handles huge 6,700+ track playlists cleanly via paged StartIndex/Limit fetches.
 */
object JellyfinApiClient {

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    fun normalizeBaseUrl(raw: String): String {
        val url = raw.trim().trimEnd('/')
        return when {
            url.startsWith("https://", ignoreCase = true) -> "https://${url.substring(8)}"
            url.startsWith("http://", ignoreCase = true) -> "http://${url.substring(7)}"
            else -> "https://$url"
        }
    }

    private val VIDEO_CONTAINERS = setOf(
        "mkv", "avi", "mov", "wmv", "flv", "webm", "m4v", "ts", "m2ts", "vob", "mpg", "mpeg", "3gp", "ogv",
    )

    fun isAudioItem(mediaType: String?, itemType: String?, container: String?): Boolean {
        if (!mediaType.isNullOrBlank()) {
            return mediaType.equals("Audio", ignoreCase = true)
        }
        if (!itemType.isNullOrBlank()) {
            return itemType.equals("Audio", ignoreCase = true)
        }
        return container?.lowercase() !in VIDEO_CONTAINERS
    }

    fun streamUrl(baseUrl: String, trackId: String): String =
        "${normalizeBaseUrl(baseUrl)}/Audio/$trackId/stream?static=true"

    fun coverUrl(baseUrl: String, itemId: String, maxWidth: Int = 300): String =
        "${normalizeBaseUrl(baseUrl)}/Items/$itemId/Images/Primary?maxWidth=$maxWidth"

    private val MTLS_HTTP_CODES = setOf(400, 401, 403, 495, 496)
    private val MTLS_BODY_HINTS = listOf(
        "no required ssl certificate",
        "ssl certificate error",
        "client certificate",
        "attention required! | cloudflare",
        "sorry, you have been blocked",
        "cf-error",
        "error 1020",
    )
    private val MTLS_SSL_HINTS = listOf(
        "certificate_required",
        "bad_certificate",
        "unknown_ca",
        "certificate_expired",
        "certificate_revoked",
        "handshake_failure",
        "ssl_error_bad_cert_alert",
        "tlsv1_alert_unknown_ca",
    )

    fun detectMtlsHttpFailure(
        httpCode: Int,
        serverHeader: String?,
        cfRayHeader: String?,
        contentType: String?,
        bodySnippet: String,
        tlsCertRequested: Boolean,
        hasClientCert: Boolean,
    ): MtlsRequiredException? {
        val isTlsDriven = tlsCertRequested && httpCode in MTLS_HTTP_CODES
        val isCloudflareBlock = httpCode == 403 &&
            (serverHeader?.contains("cloudflare", ignoreCase = true) == true || !cfRayHeader.isNullOrBlank()) &&
            contentType?.contains("json", ignoreCase = true) != true
        val bodyLower = bodySnippet.lowercase()
        val hasBodyHint = httpCode in setOf(400, 403, 495, 496) &&
            MTLS_BODY_HINTS.any { bodyLower.contains(it) }

        if (!isTlsDriven && !isCloudflareBlock && !hasBodyHint) {
            return null
        }

        val reason = if (hasClientCert) {
            MtlsErrorReason.CLIENT_CERT_REJECTED
        } else {
            MtlsErrorReason.CLIENT_CERT_REQUIRED
        }
        val detail = if (hasClientCert) {
            "mTLS client certificate rejected (HTTP $httpCode)"
        } else {
            "mTLS client certificate required (HTTP $httpCode)"
        }
        return MtlsRequiredException(
            reason = reason,
            httpCode = httpCode,
            serverHeader = serverHeader,
            tlsCertRequested = tlsCertRequested,
            message = detail,
        )
    }

    fun detectMtlsSslFailure(
        error: SSLException,
        tlsCertRequested: Boolean,
        hasClientCert: Boolean,
    ): MtlsRequiredException? {
        val causes = generateSequence<Throwable>(error) { it.cause }.toList()
        val isServerCertTrustIssue = causes.any {
            it is CertPathValidatorException || it is SSLPeerUnverifiedException
        }
        if (!tlsCertRequested && isServerCertTrustIssue) {
            return null
        }

        val matchesAlert = causes.any { cause ->
            val msg = cause.message?.lowercase().orEmpty()
            MTLS_SSL_HINTS.any { msg.contains(it) }
        }
        if (!tlsCertRequested && !matchesAlert) {
            return null
        }

        val reason = if (hasClientCert) {
            MtlsErrorReason.CLIENT_CERT_REJECTED
        } else {
            MtlsErrorReason.CLIENT_CERT_REQUIRED
        }
        val detail = if (hasClientCert) {
            "mTLS client certificate rejected during TLS handshake"
        } else {
            "mTLS client certificate required during TLS handshake"
        }
        return MtlsRequiredException(
            reason = reason,
            httpCode = null,
            serverHeader = null,
            tlsCertRequested = tlsCertRequested,
            message = detail,
            cause = error,
        )
    }

    suspend fun fetchPublicInfo(
        client: OkHttpClient,
        baseUrl: String,
        handshakeProbe: MtlsHandshakeProbe? = null,
        hasClientCert: Boolean = false,
    ): ServerPublicInfo =
        withContext(Dispatchers.IO) {
            handshakeProbe?.reset()
            val url = "${normalizeBaseUrl(baseUrl)}/System/Info/Public"
            val request = Request.Builder().url(url).get().build()
            try {
                client.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val bodySnippet = try {
                            resp.body?.string().orEmpty().take(2048)
                        } catch (_: Exception) {
                            ""
                        }
                        val mtlsError = detectMtlsHttpFailure(
                            httpCode = resp.code,
                            serverHeader = resp.header("Server"),
                            cfRayHeader = resp.header("CF-Ray"),
                            contentType = resp.header("Content-Type"),
                            bodySnippet = bodySnippet,
                            tlsCertRequested = handshakeProbe?.clientCertRequested == true,
                            hasClientCert = hasClientCert,
                        )
                        if (mtlsError != null) {
                            throw mtlsError
                        }
                        throw IOException("HTTP ${resp.code} from /System/Info/Public")
                    }
                    val body = resp.body?.string() ?: throw IOException("Empty response body")
                    val json = JSONObject(body)
                    ServerPublicInfo(
                        id = json.optString("Id", ""),
                        serverName = json.optString("ServerName", "Jellyfin"),
                        version = json.optString("Version", ""),
                        productName = json.optString("ProductName", "Jellyfin Server"),
                    )
                }
            } catch (e: MtlsRequiredException) {
                throw e
            } catch (e: SSLException) {
                val mtlsError = detectMtlsSslFailure(
                    error = e,
                    tlsCertRequested = handshakeProbe?.clientCertRequested == true,
                    hasClientCert = hasClientCert,
                )
                throw mtlsError ?: e
            }
        }

    suspend fun authenticateByName(
        client: OkHttpClient,
        baseUrl: String,
        username: String,
        password: String,
    ): AuthResult = withContext(Dispatchers.IO) {
        val url = "${normalizeBaseUrl(baseUrl)}/Users/AuthenticateByName"
        val payload = JSONObject()
            .put("Username", username)
            .put("Pw", password)
            .toString()
        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("Auth failed: HTTP ${resp.code}")
            }
            val body = resp.body?.string() ?: throw IOException("Empty auth response")
            val json = JSONObject(body)
            val user = json.optJSONObject("User") ?: throw IOException("Missing User in auth response")
            val token = json.optString("AccessToken", "")
            if (token.isBlank()) throw IOException("Missing AccessToken in auth response")
            AuthResult(
                userId = user.optString("Id", ""),
                username = user.optString("Name", username),
                accessToken = token,
                serverId = json.optString("ServerId", ""),
            )
        }
    }

    suspend fun fetchPlaylists(
        client: OkHttpClient,
        baseUrl: String,
        userId: String,
    ): List<RemotePlaylist> = withContext(Dispatchers.IO) {
        val url = "${normalizeBaseUrl(baseUrl)}/Users/$userId/Items" +
            "?IncludeItemTypes=Playlist&Recursive=true&Fields=ChildCount,PrimaryImageAspectRatio"
        val request = Request.Builder().url(url).get().build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("Playlists fetch failed: HTTP ${resp.code}")
            }
            val body = resp.body?.string() ?: throw IOException("Empty playlists response")
            val root = JSONObject(body)
            val items = root.optJSONArray("Items") ?: JSONArray()
            val out = ArrayList<RemotePlaylist>(items.length())
            for (i in 0 until items.length()) {
                val obj = items.optJSONObject(i) ?: continue
                val id = obj.optString("Id", "")
                if (id.isBlank()) continue
                val imageTags = obj.optJSONObject("ImageTags")
                val hasPrimary = imageTags != null && imageTags.has("Primary")
                out.add(
                    RemotePlaylist(
                        id = id,
                        name = obj.optString("Name", id),
                        trackCount = obj.optInt("ChildCount", 0),
                        coverItemId = if (hasPrimary) id else null,
                    ),
                )
            }
            out
        }
    }

    suspend fun fetchPlaylistTracksPaged(
        client: OkHttpClient,
        baseUrl: String,
        userId: String,
        playlistId: String,
        pageSize: Int = 500,
        initialPageSize: Int = pageSize,
        onPage: suspend (offset: Int, pageItems: List<RemoteTrack>, loaded: Int, total: Int) -> Unit = { _, _, _, _ -> },
    ): List<RemoteTrack> = withContext(Dispatchers.IO) {
        val collected = mutableListOf<RemoteTrack>()
        var offset = 0
        var total = Int.MAX_VALUE

        while (offset < total) {
            currentCoroutineContext().ensureActive()
            val pageOffset = offset
            val limit = if (offset == 0) initialPageSize else pageSize
            val url = "${normalizeBaseUrl(baseUrl)}/Playlists/$playlistId/Items" +
                "?UserId=$userId&StartIndex=$pageOffset&Limit=$limit"
            val request = Request.Builder().url(url).get().build()
            val pageItems: List<RemoteTrack>
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("Tracks fetch failed for $playlistId: HTTP ${resp.code}")
                }
                val body = resp.body?.string() ?: throw IOException("Empty tracks response")
                val root = JSONObject(body)
                total = root.optInt("TotalRecordCount", 0)
                val arr = root.optJSONArray("Items") ?: JSONArray()
                pageItems = ArrayList(arr.length())
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("Id", "")
                    if (id.isBlank()) continue
                    val artistsArr = obj.optJSONArray("Artists")
                    val artist = if (artistsArr != null && artistsArr.length() > 0) {
                        artistsArr.optString(0, "")
                    } else {
                        obj.optString("AlbumArtist", "")
                    }
                    val runTimeTicks = obj.optLong("RunTimeTicks", 0L)
                    val durationMs = if (runTimeTicks > 0L) runTimeTicks / 10_000L else 0L
                    val imageTags = obj.optJSONObject("ImageTags")
                    val hasCover = imageTags != null && imageTags.has("Primary")
                    val container = obj.optString("Container").takeIf { it.isNotBlank() }
                    val isAudio = isAudioItem(
                        mediaType = obj.optString("MediaType", ""),
                        itemType = obj.optString("Type", ""),
                        container = container,
                    )
                    pageItems.add(
                        RemoteTrack(
                            id = id,
                            title = obj.optString("Name", id),
                            artist = artist,
                            album = obj.optString("Album", ""),
                            durationMs = durationMs,
                            container = container,
                            hasCover = hasCover,
                            isAudio = isAudio,
                        ),
                    )
                }
            }

            if (pageItems.isEmpty()) break
            collected.addAll(pageItems)
            offset += pageItems.size
            onPage(pageOffset, pageItems, collected.size, total)
        }

        collected
    }
}
