package com.mobulum.jellite.playback

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.guava.future
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * Media3 BitmapLoader backed by the active server's mTLS-enabled OkHttpClient,
 * so Cloudflare mTLS cover art renders reliably on Android Auto head units.
 */
@OptIn(UnstableApi::class)
class OkHttpBitmapLoader(
    private val serviceScope: CoroutineScope,
    private val clientProvider: () -> OkHttpClient,
) : BitmapLoader {

    override fun supportsMimeType(mimeType: String): Boolean =
        mimeType.startsWith("image/")

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        serviceScope.future(Dispatchers.IO) {
            BitmapFactory.decodeByteArray(data, 0, data.size)
                ?: throw IOException("Failed to decode bitmap bytes")
        }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> =
        serviceScope.future(Dispatchers.IO) {
            val request = Request.Builder().url(uri.toString()).get().build()
            clientProvider().newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code} loading artwork $uri")
                }
                val bytes = resp.body?.bytes() ?: throw IOException("Empty artwork response")
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    ?: throw IOException("Failed to decode artwork bitmap")
            }
        }
}
