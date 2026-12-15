package com.roadwatch.app.media

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.roadwatch.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

/**
 * Exports captured dashcam MP4 clips to DCIM/RoadWatch in MediaStore with explicit DATE_TAKEN
 * metadata so Google Photos surfaces them immediately at the top of the device camera feed,
 * and returns the content:// URI for automatic 7-day retention cleanup.
 */
class PhotosVaultExporter(private val context: Context) {

    suspend fun exportVideoToPhotos(sourceVideoFile: File): String = withContext(Dispatchers.IO) {
        if (!sourceVideoFile.exists() || sourceVideoFile.length() == 0L) return@withContext ""
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext ""

        val nowMs = System.currentTimeMillis()
        val nowSec = nowMs / 1000L

        runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, sourceVideoFile.name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_DCIM}/${if (BuildConfig.INTERNAL_TESTING) "RoadWatch Internal" else "RoadWatch"}"
                )
                put(MediaStore.Video.Media.DATE_TAKEN, nowMs)
                put(MediaStore.Video.Media.DATE_ADDED, nowSec)
                put(MediaStore.Video.Media.DATE_MODIFIED, nowSec)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext ""

            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceVideoFile).use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            }
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri.toString()
        }.getOrDefault("")
    }
}
