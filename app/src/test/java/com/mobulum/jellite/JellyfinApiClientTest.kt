package com.mobulum.jellite

import com.mobulum.jellite.data.api.JellyfinApiClient
import com.mobulum.jellite.data.api.MtlsErrorReason
import com.mobulum.jellite.data.api.MtlsRequiredException
import com.mobulum.jellite.security.MtlsHandshakeProbe
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.security.cert.CertPathValidatorException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

class JellyfinApiClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun fetchesPublicInfoAuthAndPlaylists() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("X-Emby-Token", "tok-123").build())
            }
            .build()

        server.enqueue(
            MockResponse().setBody("""{"Id":"srv-1","ServerName":"Jellite","Version":"1.0","ProductName":"Jellyfin Server"}"""),
        )
        val info = JellyfinApiClient.fetchPublicInfo(client, baseUrl)
        assertEquals("Jellite", info.serverName)
        assertEquals("srv-1", info.id)

        server.enqueue(
            MockResponse().setBody("""{"User":{"Id":"u1","Name":"demo"},"AccessToken":"tok-123","ServerId":"srv-1"}"""),
        )
        val auth = JellyfinApiClient.authenticateByName(client, baseUrl, "demo", "secret")
        assertEquals("u1", auth.userId)
        assertEquals("tok-123", auth.accessToken)

        server.enqueue(
            MockResponse().setBody(
                """{"Items":[{"Id":"pl-1","Name":"Road Trip","ChildCount":6700,"ImageTags":{"Primary":"pl-1"}}],"TotalRecordCount":1}""",
            ),
        )
        val playlists = JellyfinApiClient.fetchPlaylists(client, baseUrl, "u1")
        assertEquals(1, playlists.size)
        assertEquals("Road Trip", playlists[0].name)
        assertEquals(6700, playlists[0].trackCount)

        // Verify X-Emby-Token was forwarded on playlist request
        server.takeRequest()
        server.takeRequest()
        val plReq = server.takeRequest()
        assertEquals("tok-123", plReq.getHeader("X-Emby-Token"))
    }

    @Test
    fun paginatesLargePlaylistTracksUntilTotalRecordCount() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val client = OkHttpClient()

        server.enqueue(
            MockResponse().setBody(
                """{"TotalRecordCount":3,"Items":[{"Id":"t1","Name":"One","Artists":["A"],"Album":"Al","RunTimeTicks":1200000000,"Container":"flac","ImageTags":{"Primary":"t1"}},{"Id":"t2","Name":"Two","Artists":["B"],"Album":"Al","RunTimeTicks":2000000000,"Container":"flac"}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"TotalRecordCount":3,"Items":[{"Id":"t3","Name":"Three","AlbumArtist":"C","RunTimeTicks":1800000000,"Container":"m4a"}]}""",
            ),
        )

        val tracks = JellyfinApiClient.fetchPlaylistTracksPaged(
            client = client,
            baseUrl = baseUrl,
            userId = "u1",
            playlistId = "pl-1",
            pageSize = 2,
        )
        assertEquals(3, tracks.size)
        assertEquals("flac", tracks[0].container)
        assertEquals(120_000L, tracks[0].durationMs)
        assertTrue(tracks[0].hasCover)
        assertEquals("C", tracks[2].artist)
        assertEquals(2, server.requestCount)
        assertTrue(server.takeRequest().path!!.contains("StartIndex=0&Limit=2"))
        assertTrue(server.takeRequest().path!!.contains("StartIndex=2&Limit=2"))
    }

    @Test
    fun normalizesBaseUrlCaseInsensitively() {
        assertEquals(
            "https://music.example.com",
            JellyfinApiClient.normalizeBaseUrl("  HTTPS://music.example.com/  "),
        )
        assertEquals(
            "http://192.168.1.50:8096",
            JellyfinApiClient.normalizeBaseUrl("HTTP://192.168.1.50:8096/"),
        )
        assertEquals(
            "https://music.example.com",
            JellyfinApiClient.normalizeBaseUrl("music.example.com"),
        )
    }

    @Test
    fun emitsIncrementalPagesWithSmallerInitialPageSize() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val client = OkHttpClient()

        server.enqueue(
            MockResponse().setBody(
                """{"TotalRecordCount":5,"Items":[{"Id":"t1","Name":"One","Artists":["A"],"Album":"Al","RunTimeTicks":1000000000},{"Id":"t2","Name":"Two","Artists":["B"],"Album":"Al","RunTimeTicks":1000000000}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"TotalRecordCount":5,"Items":[{"Id":"t3","Name":"Three","Artists":["C"],"Album":"Al","RunTimeTicks":1000000000},{"Id":"t4","Name":"Four","Artists":["D"],"Album":"Al","RunTimeTicks":1000000000},{"Id":"t5","Name":"Five","Artists":["E"],"Album":"Al","RunTimeTicks":1000000000}]}""",
            ),
        )

        val pages = mutableListOf<Triple<Int, Int, Int>>()
        val tracks = JellyfinApiClient.fetchPlaylistTracksPaged(
            client = client,
            baseUrl = baseUrl,
            userId = "u1",
            playlistId = "pl-1",
            pageSize = 3,
            initialPageSize = 2,
        ) { offset, pageItems, loaded, total ->
            pages.add(Triple(offset, pageItems.size, loaded))
            assertEquals(5, total)
        }

        assertEquals(5, tracks.size)
        assertEquals(listOf(Triple(0, 2, 2), Triple(2, 3, 5)), pages)
        assertTrue(server.takeRequest().path!!.contains("StartIndex=0&Limit=2"))
        assertTrue(server.takeRequest().path!!.contains("StartIndex=2&Limit=3"))
    }

    @Test
    fun detectsAudioVsVideoItems() {
        assertTrue(JellyfinApiClient.isAudioItem("Audio", "Audio", "flac"))
        assertFalse(JellyfinApiClient.isAudioItem("Video", "Movie", "mp4"))
        assertFalse(JellyfinApiClient.isAudioItem("", "MusicVideo", "mp4"))
        assertFalse(JellyfinApiClient.isAudioItem("", "", "mkv"))
        assertFalse(JellyfinApiClient.isAudioItem("", "", "AVI"))
        assertTrue(JellyfinApiClient.isAudioItem("", "", "m4a"))
        assertTrue(JellyfinApiClient.isAudioItem("", "", "mp3"))
    }

    @Test
    fun parsesMixedAudioAndVideoPlaylistItems() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        server.enqueue(
            MockResponse().setBody(
                """{"TotalRecordCount":2,"Items":[{"Id":"a1","Name":"Song","MediaType":"Audio","Type":"Audio","Container":"flac"},{"Id":"v1","Name":"Clip","MediaType":"Video","Type":"Video","Container":"mp4"}]}""",
            ),
        )
        val tracks = JellyfinApiClient.fetchPlaylistTracksPaged(OkHttpClient(), baseUrl, "u1", "pl-mixed")
        assertEquals(2, tracks.size)
        assertTrue(tracks[0].isAudio)
        assertFalse(tracks[1].isAudio)
    }

    @Test(expected = IOException::class)
    fun throwsOnUnauthorizedResponse() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        server.enqueue(MockResponse().setResponseCode(401))
        JellyfinApiClient.authenticateByName(OkHttpClient(), baseUrl, "bad", "creds")
    }

    @Test
    fun detectsCloudflare403HtmlAsMtlsRequired() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setHeader("Server", "cloudflare")
                .setHeader("CF-Ray", "abc123-WAW")
                .setHeader("Content-Type", "text/html; charset=UTF-8")
                .setBody("<html><head><title>Attention Required! | Cloudflare</title></head></html>"),
        )
        val caught = try {
            JellyfinApiClient.fetchPublicInfo(OkHttpClient(), baseUrl, hasClientCert = false)
            null
        } catch (e: MtlsRequiredException) {
            e
        }
        assertNotNull(caught)
        assertEquals(MtlsErrorReason.CLIENT_CERT_REQUIRED, caught!!.reason)
        assertEquals(403, caught.httpCode)
        assertEquals("cloudflare", caught.serverHeader)
    }

    @Test
    fun detectsCloudflare403WithClientCertAsRejected() {
        val err = JellyfinApiClient.detectMtlsHttpFailure(
            httpCode = 403,
            serverHeader = "cloudflare",
            cfRayHeader = "xyz789-WAW",
            contentType = "text/html; charset=UTF-8",
            bodySnippet = "<title>Attention Required! | Cloudflare</title>",
            tlsCertRequested = true,
            hasClientCert = true,
        )
        assertNotNull(err)
        assertEquals(MtlsErrorReason.CLIENT_CERT_REJECTED, err!!.reason)
        assertEquals(403, err.httpCode)
    }

    @Test
    fun detectsNginx400MissingClientCert() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setHeader("Content-Type", "text/html")
                .setBody("<html><center>400 No required SSL certificate was sent</center></html>"),
        )
        val caught = try {
            JellyfinApiClient.fetchPublicInfo(OkHttpClient(), baseUrl, hasClientCert = false)
            null
        } catch (e: MtlsRequiredException) {
            e
        }
        assertNotNull(caught)
        assertEquals(MtlsErrorReason.CLIENT_CERT_REQUIRED, caught!!.reason)
        assertEquals(400, caught.httpCode)
    }

    @Test
    fun detectsPlain403WhenTlsCertWasRequested() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        server.enqueue(MockResponse().setResponseCode(403).setBody("Forbidden"))
        val probe = MtlsHandshakeProbe()
        probe.recordCertificateRequest(null)
        val err = JellyfinApiClient.detectMtlsHttpFailure(
            httpCode = 403,
            serverHeader = "nginx",
            cfRayHeader = null,
            contentType = "text/plain",
            bodySnippet = "Forbidden",
            tlsCertRequested = probe.clientCertRequested,
            hasClientCert = false,
        )
        assertNotNull(err)
        assertEquals(MtlsErrorReason.CLIENT_CERT_REQUIRED, err!!.reason)
        assertTrue(err.tlsCertRequested)
    }

    @Test
    fun detectsTlsCertificateRequiredAndIgnoresServerTrustFailure() {
        val tlsReqErr = JellyfinApiClient.detectMtlsSslFailure(
            error = SSLHandshakeException("Received fatal alert: certificate_required"),
            tlsCertRequested = false,
            hasClientCert = false,
        )
        assertNotNull(tlsReqErr)
        assertEquals(MtlsErrorReason.CLIENT_CERT_REQUIRED, tlsReqErr!!.reason)

        val serverTrustErr = JellyfinApiClient.detectMtlsSslFailure(
            error = SSLException("Trust anchor not found", CertPathValidatorException("Untrusted server CA")),
            tlsCertRequested = false,
            hasClientCert = false,
        )
        assertNull(serverTrustErr)
    }
}
