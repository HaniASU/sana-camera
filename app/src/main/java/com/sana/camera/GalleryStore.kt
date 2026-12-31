package com.sana.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.MediaStore.Images.Media
import android.util.Size
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** Blocking operations. Call from the photo worker, never the UI or camera callback. */
object GalleryStore {
    private const val LAST = "last_published_uri"
    private val timestamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS", Locale.ROOT)
    private fun prefs(context: Context) = context.getSharedPreferences("gallery", Context.MODE_PRIVATE)

    private const val PREFIX = "SANA_"
    private val folder = "${Environment.DIRECTORY_PICTURES}/Sana/"
    private val collection = Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    fun cleanupPending(context: Context) {
        // Atomic predicates prevent cleanup racing with publication.
        val cutoff = System.currentTimeMillis() / 1000 - 86400L
        runCatching {
            context.contentResolver.delete(MediaStore.setIncludePending(collection),
                "${Media.IS_PENDING}=1 AND ${Media.OWNER_PACKAGE_NAME}=? AND " +
                    "${Media.RELATIVE_PATH}=? AND ${Media.DISPLAY_NAME} GLOB ? AND " +
                    "${Media.DATE_ADDED}>0 AND ${Media.DATE_ADDED}<?",
                arrayOf(context.packageName, folder, "$PREFIX*", cutoff.toString()))
        }
    }

    fun save(context: Context, encode: (OutputStream) -> Unit): Uri =
        write(context, "jpg", "image/jpeg", encode)

    fun saveDng(context: Context, encode: (OutputStream) -> Unit): Uri =
        write(context, "dng", "image/x-adobe-dng", encode)

    private fun write(context: Context, ext: String, mime: String, encode: (OutputStream) -> Unit): Uri {
        val resolver = context.contentResolver
        val now = Instant.now()
        val stamp = timestamp.format(now.atZone(ZoneId.systemDefault()))
        val suffix = UUID.randomUUID().toString().take(8)
        val values = ContentValues().apply {
            put(Media.DISPLAY_NAME, "$PREFIX${stamp}_$suffix.$ext")
            put(Media.MIME_TYPE, mime)
            put(Media.RELATIVE_PATH, folder)
            put(Media.DATE_TAKEN, now.toEpochMilli())
            put(Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("Cannot create photo")
        try {
            val file = resolver.openFileDescriptor(uri, "w") ?: throw IOException("Cannot open photo")
            ParcelFileDescriptor.AutoCloseOutputStream(file).buffered(64 * 1024).use { stream ->
                encode(stream)
                stream.flush()
                if (file.statSize == 0L) throw IOException("Empty photo")
            }
            val publish = ContentValues().apply { put(Media.IS_PENDING, 0) }
            if (resolver.update(uri, publish, null, null) != 1) throw IOException("Cannot publish photo")
        } catch (failure: Throwable) {
            try {
                resolver.delete(uri, null, null)
            } catch (cleanup: Exception) {
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
        if (ext == "jpg") prefs(context).edit().putString(LAST, uri.toString()).apply()
        return uri
    }

    fun thumbnail(context: Context, uri: Uri): Bitmap? = try {
        context.contentResolver.loadThumbnail(uri, Size(192, 192), null)
    } catch (_: Exception) {
        null // Deletion or a provider error must not turn a saved capture into a failure.
    }

    fun last(context: Context): Uri? {
        val uri = Uri.parse(prefs(context).getString(LAST, null) ?: return null)
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use {
                if (it.statSize == 0L) null else uri
            }
        } catch (_: Exception) {
            null
        }
    }
}
