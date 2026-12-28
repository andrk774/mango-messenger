package com.mango.messenger.ui.conversation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.util.LruCache
import kotlinx.coroutines.CancellationException

internal data class AttachmentThumbnail(val bitmap: Bitmap? = null, val durationMs: Long? = null, val failed: Boolean = false)

/** Small memory-only previews, never copied to public storage. Original bytes are untouched. */
internal object AttachmentThumbnails {
    private val cache = object : LruCache<String, AttachmentThumbnail>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: AttachmentThumbnail) = value.bitmap?.allocationByteCount ?: 64
    }
    fun load(context: Context, item: SelectedAttachment): AttachmentThumbnail {
        val key = "${item.uri}:${item.size}:${item.mime}"
        cache.get(key)?.let { return it }
        val result = try {
            when {
                item.mime.startsWith("video/") -> {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(context, item.uri)
                        AttachmentThumbnail(retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 256, 256), retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull())
                    } finally { retriever.release() }
                }
                item.mime == "application/pdf" || item.name.endsWith(".pdf", true) -> {
                    val descriptor = requireNotNull(context.contentResolver.openFileDescriptor(item.uri, "r"))
                    descriptor.use { PdfRenderer(it).use { renderer ->
                        require(renderer.pageCount > 0)
                        renderer.openPage(0).use { page ->
                            val scale = 256f / maxOf(page.width, page.height).coerceAtLeast(1)
                            val bitmap = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                            bitmap.eraseColor(android.graphics.Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            AttachmentThumbnail(bitmap)
                        }
                    } }
                }
                else -> AttachmentThumbnail()
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { AttachmentThumbnail(failed = true) }
        if (!result.failed) cache.put(key, result)
        return result
    }
}
