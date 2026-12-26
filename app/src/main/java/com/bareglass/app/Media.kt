package com.bareglass.app

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory

/** Un video y cómo pedirlo. El visor y el análisis de vibración lo abren exactamente igual. */
class VideoSource(val uri: Uri, val hls: Boolean, val referer: String?, val name: String) {
    val online: Boolean get() = uri.scheme == "http" || uri.scheme == "https"

    fun item(): MediaItem {
        val b = MediaItem.Builder().setUri(uri)
        if (hls) b.setMimeType(MimeTypes.APPLICATION_M3U8)
        return b.build()
    }

    fun factory(ctx: Context): DefaultMediaSourceFactory {
        val http = DefaultHttpDataSource.Factory().setUserAgent(LinkResolver.UA).setAllowCrossProtocolRedirects(true)
        referer?.let { http.setDefaultRequestProperties(mapOf("Referer" to it)) }
        return DefaultMediaSourceFactory(DefaultDataSource.Factory(ctx, http))
    }
}
