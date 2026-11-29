package com.earshot.app.playback

import android.content.Context
import android.os.Bundle
import androidx.media3.common.MediaItem
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Row 37 C9: the car's play button and progress bar in the artwork's colour. The playing item's
 * metadata carries KEY_MEDIA_ACCENT_COLOR (for dark car screens) and KEY_MEDIA_ACCENT_COLOR_DARK (for
 * light ones); per androidx.car.app.mediaextensions.MetadataExtras "the host uses its default
 * colors if the contrast requirements are not met". Remove this file and its two calls in
 * PlaybackService (or set CarRows.ACCENT_FROM_ART = false) if the car ignores it.
 */
internal object CarAccent {
    private val cache = ConcurrentHashMap<String, Int>()

    /** The artwork's main colour as 0xRRGGBB, from a 24 x 24 copy; null when it can't be loaded. */
    suspend fun artRgb(context: Context, url: String): Int? {
        cache[url]?.let { return it }
        return try {
            val request = ImageRequest.Builder(context).data(url).size(24, 24).allowHardware(false).build()
            val result = SingletonImageLoader.get(context).execute(request)
            if (result !is SuccessResult) return null
            withContext(Dispatchers.Default) {
                val bitmap = result.image.toBitmap(24, 24)
                val px = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(px, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                CarRows.averageRgb(px)
            }.also { cache[url] = it }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }

    /** [item] with the accent colours for [rgb], or null when it already has them. */
    fun withAccent(item: MediaItem, rgb: Int): MediaItem? {
        val onDark = CarRows.accentOnDark(rgb)
        val onLight = CarRows.accentOnLight(rgb)
        val old = item.mediaMetadata.extras
        if (old != null && old.getLong(CarRows.KEY_MEDIA_ACCENT_COLOR, 0L) == onDark &&
            old.getLong(CarRows.KEY_MEDIA_ACCENT_COLOR_DARK, 0L) == onLight
        ) {
            return null
        }
        val extras = if (old != null) Bundle(old) else Bundle()
        extras.putLong(CarRows.KEY_MEDIA_ACCENT_COLOR, onDark)
        extras.putLong(CarRows.KEY_MEDIA_ACCENT_COLOR_DARK, onLight)
        return item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build()).build()
    }
}
