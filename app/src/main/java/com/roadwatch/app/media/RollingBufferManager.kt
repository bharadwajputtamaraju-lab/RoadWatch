package com.roadwatch.app.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.StatFs
import android.util.Log
import com.roadwatch.app.BuildConfig
import com.roadwatch.app.domain.telemetry.TelemetrySidecarStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Metadata for an individual raw recording segment inside the private Drive Ring Buffer,
 * allowing users to browse, watch, scrub, pin, export, and manually flag any moment in-app.
 */
data class RawDriveChunk(
    val file: File,
    val startTimeMs: Long,
    val durationMs: Long,
    val sizeBytes: Long,
    val isPinned: Boolean,
    val isScanned: Boolean,
    val isActivelyRecording: Boolean,
    val peakSpeedKmh: Float,
    val hasGps: Boolean,
    val thumbnailPath: String
)

/**
 * Configurable Private Ring Buffer Manager (1 / 2 / 4 / 8 / 16 GB) in crash-safe 2-minute chunks:
 * - Stored strictly in app-private cacheDir/rolling_buffer/ (invisible to Google Photos!)
 * - Every 2-minute MP4 chunk has a 1 Hz synchronized .jsonl telemetry sidecar
 * - Auto-evicts oldest unpinned chunks when total ring usage exceeds configured GB cap
 * - Supports zero-cost chunk pinning for crashes/flags on 8-hour highway trips
 */
class RollingBufferManager(private val context: Context) {

    companion object {
        const val SEGMENT_DURATION_MS = 120_000L // Crash-safe 2-minute continuous chunks
        private const val MIN_FREE_DISK_RESERVE_BYTES = 500L * 1024L * 1024L // Keep >= 500 MB free
        private const val PINNED_PREFIX = "pinned_"
        private const val TAG = "RollingBufferManager"

        internal fun segmentsThroughEvent(segments: List<File>, event: File?): List<File> {
            if (event == null) return segments
            val index = segments.indexOfFirst { it.absolutePath == event.absolutePath }
            return if (index >= 0) segments.take(index + 1) else emptyList()
        }

        /**
         * Safely migrates `.mp4`, `.jsonl`, and `.scanned` files from a legacy cache directory
         * into the persistent destination directory without losing data. Never deletes a source
         * file unless the destination file exists with verified size >= source size.
         */
        internal fun migrateDirectoryContents(sourceDir: File, destDir: File): Int {
            if (!sourceDir.exists() || !sourceDir.isDirectory) return 0
            if (sourceDir.absolutePath == destDir.absolutePath) return 0
            destDir.mkdirs()
            var migrated = 0
            sourceDir.listFiles()?.forEach { src ->
                if (!src.isFile) return@forEach
                val ext = src.extension.lowercase()
                if (ext != "mp4" && ext != "jsonl" && ext != "scanned") return@forEach
                val dst = File(destDir, src.name)
                runCatching {
                    val srcLen = src.length()
                    if (!dst.exists() || dst.length() < srcLen) {
                        if (!src.renameTo(dst)) {
                            src.copyTo(dst, overwrite = true)
                            if (dst.exists() && dst.length() >= srcLen) {
                                src.delete()
                            }
                        }
                        if (dst.exists() && dst.length() >= srcLen) {
                            migrated++
                        }
                    } else {
                        src.delete()
                    }
                }
            }
            return migrated
        }
    }

    /**
     * Stored in app-private filesDir/rolling_buffer (still 100% invisible to Google Photos,
     * capped strictly by enforceRingBudget, and NEVER randomly purged by Android's cacheDir cleaner!).
     */
    val bufferDir: File
        get() = File(context.filesDir, "rolling_buffer").apply { mkdirs() }

    private val legacyCacheBufferDir: File
        get() = File(context.cacheDir, "rolling_buffer")

    private val legacyExternalCacheBufferDir: File?
        get() = context.externalCacheDir?.let { File(it, "rolling_buffer") }

    private val chunkThumbsDir: File
        get() = File(context.cacheDir, "chunk_thumbs").apply { mkdirs() }

    val incidentsDir: File
        get() = File(context.filesDir, "incidents").apply { mkdirs() }

    private val completedSegments = CopyOnWriteArrayList<File>()
    private val migrationLock = Any()

    internal fun allCandidateBufferDirs(): List<File> = listOfNotNull(
        bufferDir,
        legacyCacheBufferDir.takeIf { it.exists() && it.isDirectory },
        legacyExternalCacheBufferDir?.takeIf { it.exists() && it.isDirectory }
    ).distinctBy { it.absolutePath }

    private fun listAllBufferMp4s(): List<File> {
        return allCandidateBufferDirs()
            .flatMap { dir ->
                dir.listFiles { f -> f.isFile && f.extension.equals("mp4", true) }.orEmpty().toList()
            }
            .distinctBy { it.name }
    }

    /**
     * Thread-safe, idempotent migration moving any raw ring segments from legacy cacheDir/rolling_buffer
     * and externalCacheDir/rolling_buffer into persistent app-private filesDir/rolling_buffer.
     */
    fun migrateLegacyCacheBufferIfNeeded(): Int {
        synchronized(migrationLock) {
            var count = 0
            count += migrateDirectoryContents(legacyCacheBufferDir, bufferDir)
            legacyExternalCacheBufferDir?.let { extDir ->
                count += migrateDirectoryContents(extDir, bufferDir)
            }
            return count
        }
    }

    fun createNextSegmentFile(): File {
        val timestamp = System.currentTimeMillis()
        return File(bufferDir, "chunk_$timestamp.mp4")
    }

    fun registerCompletedSegment(segmentFile: File, maxRingSizeGb: Int = 4, activeFile: File? = null) {
        if (segmentFile.exists() && segmentFile.length() > 1024L) {
            completedSegments.add(segmentFile)
        }
        enforceRingBudget(maxRingSizeGb = maxRingSizeGb, activeFile = activeFile)
    }

    /**
     * Enforces the user's configured ring cap (1..16 GB) and disk safety margin by evicting
     * the oldest unpinned chunks (plus their sidecar & scanned markers).
     */
    fun enforceRingBudget(maxRingSizeGb: Int, activeFile: File? = null) {
        val maxBytes = maxRingSizeGb.coerceIn(1, 16).toLong() * 1024L * 1024L * 1024L
        val allMp4s = bufferDir.listFiles { f -> f.isFile && f.extension.equals("mp4", true) }
            .orEmpty()
            .sortedBy { it.lastModified() }

        var totalBytes = allMp4s.sumOf { it.length() }
        var freeDisk = availableFreeStorageBytes()

        for (mp4 in allMp4s) {
            if (totalBytes <= maxBytes && freeDisk >= MIN_FREE_DISK_RESERVE_BYTES) break
            if (activeFile != null && mp4.absolutePath == activeFile.absolutePath) continue
            if (mp4.name.startsWith(PINNED_PREFIX)) continue
            if (BuildConfig.INTERNAL_TESTING && InternalEventRetention.isHeld(mp4, System.currentTimeMillis())) continue

            val size = mp4.length()
            deleteChunkAndSidecars(mp4)
            completedSegments.remove(mp4)
            totalBytes -= size
            freeDisk += size
        }

        // Remove any orphaned sidecar/marker files whose MP4 no longer exists
        bufferDir.listFiles()?.forEach { f ->
            if (f.extension == "jsonl" || f.extension == "scanned" ||
                (BuildConfig.INTERNAL_TESTING && f.extension in setOf("scan-failed", "event-held"))
            ) {
                val matchingMp4 = File(bufferDir, "${f.nameWithoutExtension}.mp4")
                if (!matchingMp4.exists()) f.delete()
            }
        }
        completedSegments.removeAll { !it.exists() }
    }

    /**
     * Backward-compatible wrapper called on app startup/cleanup.
     */
    fun purgeExpiredSegments(activeFile: File? = null, maxRingSizeGb: Int = 4) {
        enforceRingBudget(maxRingSizeGb = maxRingSizeGb, activeFile = activeFile)
    }

    /**
     * Zero-cost chunk pinning: renames chunk & sidecar with pinned_ prefix so an 8-hour drive
     * never overwrites a crash or flagged moment before background scanning runs.
     */
    fun pinChunk(chunkFile: File): File {
        if (!chunkFile.exists() || chunkFile.name.startsWith(PINNED_PREFIX)) return chunkFile
        val parentDir = chunkFile.parentFile ?: bufferDir
        val pinnedMp4 = File(parentDir, "$PINNED_PREFIX${chunkFile.name}")
        val oldSidecar = TelemetrySidecarStore.sidecarFileFor(chunkFile)
        val newSidecar = TelemetrySidecarStore.sidecarFileFor(pinnedMp4)
        val oldScanned = TelemetrySidecarStore.scannedMarkerFor(chunkFile)
        val newScanned = TelemetrySidecarStore.scannedMarkerFor(pinnedMp4)
        return if (chunkFile.renameTo(pinnedMp4)) {
            if (oldSidecar.exists()) oldSidecar.renameTo(newSidecar)
            if (oldScanned.exists()) oldScanned.renameTo(newScanned)
            if (BuildConfig.INTERNAL_TESTING) {
                val hold = InternalEventRetention.markerFor(chunkFile)
                if (hold.exists() && !hold.renameTo(InternalEventRetention.markerFor(pinnedMp4))) {
                    Log.w(TAG, "Pinned chunk event-retention marker could not be moved.")
                }
                val failure = InternalScanFailureStore.markerFor(chunkFile)
                if (failure.exists() && !failure.renameTo(InternalScanFailureStore.markerFor(pinnedMp4))) {
                    Log.w(TAG, "Pinned chunk scan-failure marker could not be moved.")
                }
            }
            completedSegments.remove(chunkFile)
            completedSegments.add(pinnedMp4)
            pinnedMp4
        } else {
            chunkFile
        }
    }

    /**
     * Returns all finalized MP4 chunks in the private ring buffer that haven't been scanned
     * by the background violation AI yet, oldest first (so they are scanned before rollover!).
     */
    fun unpinChunk(chunkFile: File): File {
        if (BuildConfig.INTERNAL_TESTING) {
            val hold = InternalEventRetention.markerFor(chunkFile)
            if (hold.exists() && !hold.delete()) Log.w(TAG, "Could not release raw event hold.")
        }
        if (!chunkFile.exists() || !chunkFile.name.startsWith(PINNED_PREFIX)) return chunkFile
        val parentDir = chunkFile.parentFile ?: bufferDir
        val unpinnedName = chunkFile.name.removePrefix(PINNED_PREFIX)
        val unpinnedMp4 = File(parentDir, unpinnedName)
        val oldSidecar = TelemetrySidecarStore.sidecarFileFor(chunkFile)
        val newSidecar = TelemetrySidecarStore.sidecarFileFor(unpinnedMp4)
        val oldScanned = TelemetrySidecarStore.scannedMarkerFor(chunkFile)
        val newScanned = TelemetrySidecarStore.scannedMarkerFor(unpinnedMp4)
        return if (chunkFile.renameTo(unpinnedMp4)) {
            if (oldSidecar.exists()) oldSidecar.renameTo(newSidecar)
            if (oldScanned.exists()) oldScanned.renameTo(newScanned)
            if (BuildConfig.INTERNAL_TESTING) {
                val failure = InternalScanFailureStore.markerFor(chunkFile)
                if (failure.exists() && !failure.renameTo(InternalScanFailureStore.markerFor(unpinnedMp4))) {
                    Log.w(TAG, "Unpinned chunk scan-failure marker could not be moved.")
                }
            }
            completedSegments.remove(chunkFile)
            completedSegments.add(unpinnedMp4)
            unpinnedMp4
        } else {
            chunkFile
        }
    }

    fun deleteRawChunk(chunkFile: File) {
        deleteChunkAndSidecars(chunkFile)
        completedSegments.remove(chunkFile)
        runCatching { File(chunkThumbsDir, "${chunkFile.nameWithoutExtension}.jpg").delete() }
    }

    fun countCompletedSegments(activeFile: File? = null): Int {
        return listAllBufferMp4s()
            .count { file ->
                file.length() > 1024L &&
                    (activeFile == null || file.absolutePath != activeFile.absolutePath)
            }
    }

    suspend fun listRawDriveChunks(activeFile: File? = null): List<RawDriveChunk> =
        withContext(Dispatchers.IO) {
            migrateLegacyCacheBufferIfNeeded()
            val allMp4s = listAllBufferMp4s()
                .filter { it.length() > 1024L || (activeFile != null && it.absolutePath == activeFile.absolutePath) }
                .sortedByDescending { it.lastModified() }

            allMp4s.map { file ->
                val isLive = activeFile != null && file.absolutePath == activeFile.absolutePath
                val samples = TelemetrySidecarStore.readSamples(TelemetrySidecarStore.sidecarFileFor(file))
                val peakSpeed = samples.maxOfOrNull { it.speedKmh } ?: 0f
                val hasGps = samples.any { it.lat != 0.0 || it.lng != 0.0 }
                val durationMs = if (isLive) {
                    samples.lastOrNull()?.offsetMs ?: 0L
                } else {
                    readDurationMs(file).takeIf { it > 0L } ?: (samples.lastOrNull()?.offsetMs ?: 0L)
                }
                val startTimeMs = samples.firstOrNull()?.epochMs?.takeIf { it > 0L }
                    ?: parseChunkTimestampFromName(file.name)
                    ?: (file.lastModified() - durationMs).coerceAtLeast(0L)
                val thumbPath = if (isLive) "" else ensureChunkThumbnail(file)

                RawDriveChunk(
                    file = file,
                    startTimeMs = startTimeMs,
                    durationMs = durationMs,
                    sizeBytes = file.length(),
                    isPinned = file.name.startsWith(PINNED_PREFIX) ||
                        (BuildConfig.INTERNAL_TESTING && InternalEventRetention.isHeld(file, System.currentTimeMillis())),
                    isScanned = TelemetrySidecarStore.scannedMarkerFor(file).exists(),
                    isActivelyRecording = isLive,
                    peakSpeedKmh = peakSpeed,
                    hasGps = hasGps,
                    thumbnailPath = thumbPath
                )
            }
        }

    private fun parseChunkTimestampFromName(fileName: String): Long? {
        val base = fileName.removePrefix(PINNED_PREFIX).removePrefix("chunk_").substringBeforeLast('.')
        return base.toLongOrNull()
    }

    private fun ensureChunkThumbnail(videoFile: File): String {
        val thumbFile = File(chunkThumbsDir, "${videoFile.nameWithoutExtension}.jpg")
        if (thumbFile.exists() && thumbFile.length() > 512L) return thumbFile.absolutePath
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(videoFile.absolutePath)
            val raw = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return ""
            val targetW = 320
            val scaled = if (raw.width > targetW) {
                val targetH = ((raw.height.toFloat() / raw.width.toFloat()) * targetW).toInt().coerceAtLeast(120)
                Bitmap.createScaledBitmap(raw, targetW, targetH, true).also {
                    if (it !== raw) raw.recycle()
                }
            } else {
                raw
            }
            FileOutputStream(thumbFile).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 78, out)
            }
            scaled.recycle()
            thumbFile.absolutePath
        } catch (_: Throwable) {
            ""
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun hasCompletedSegments(activeFile: File? = null): Boolean {
        return listAllBufferMp4s()
            .any { file ->
                file.length() > 1024L &&
                    (activeFile == null || file.absolutePath != activeFile.absolutePath)
            }
    }

    fun getUnscannedCompletedChunks(activeFile: File? = null): List<File> {
        migrateLegacyCacheBufferIfNeeded()
        return listAllBufferMp4s()
            .filter { file ->
                file.length() > 8 * 1024L &&
                    (activeFile == null || file.absolutePath != activeFile.absolutePath) &&
                    !TelemetrySidecarStore.scannedMarkerFor(file).exists()
            }
            .sortedBy { it.lastModified() }
    }

    fun markChunkScanned(chunkFile: File) {
        runCatching {
            TelemetrySidecarStore.scannedMarkerFor(chunkFile).writeText(System.currentTimeMillis().toString())
        }
    }

    fun currentRingUsageBytes(): Long {
        return allCandidateBufferDirs().sumOf { dir ->
            dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
        }
    }

    fun availableFreeStorageBytes(): Long = runCatching {
        StatFs(context.filesDir.absolutePath).availableBytes
    }.getOrDefault(0L)

    fun availableFreeStorageGb(): Double =
        availableFreeStorageBytes().toDouble() / (1024.0 * 1024.0 * 1024.0)

    /**
     * Locks the last [targetDurationMs] of pre+post event footage into filesDir/incidents/.
     * Standard violations lock 35s (30s pre + 5s post); Priority Accidents lock 45s (30s pre + 15s post).
     */
    suspend fun lockIncidentSegments(
        justFinishedSegment: File?,
        targetDurationMs: Long = 35_000L,
        onPreservedSources: (List<File>) -> Unit = {}
    ): File? =
        withContext(Dispatchers.IO) {
            migrateLegacyCacheBufferIfNeeded()
            if (justFinishedSegment != null &&
                justFinishedSegment.exists() &&
                justFinishedSegment.length() > 1024L &&
                completedSegments.none { it.absolutePath == justFinishedSegment.absolutePath }
            ) {
                completedSegments.add(justFinishedSegment)
            }

            val allCompleted = listAllBufferMp4s()
                .filter { it.length() > 1024L }
                .sortedBy { it.lastModified() }
                .let { if (BuildConfig.INTERNAL_TESTING) segmentsThroughEvent(it, justFinishedSegment) else it }

            if (allCompleted.isEmpty()) return@withContext null

            val latest = allCompleted.last()
            val destination = File(incidentsDir, "incident_${System.currentTimeMillis()}.mp4")

            // If latest chunk already covers the requested pre+post window, trim cleanly;
            // otherwise merge previous + latest chunk so pre-event lead-in is preserved!
            val latestDurationMs = readDurationMs(latest)
            val minDirectTrimMs = (targetDurationMs - 8_000L).coerceAtLeast(25_000L)
            if (latestDurationMs >= minDirectTrimMs) {
                val startUs = ((latestDurationMs - targetDurationMs).coerceAtLeast(0L)) * 1000L
                val endUs = latestDurationMs * 1000L
                if (VideoClipTrimmer.trimSubClip(latest, destination, startUs, endUs)) {
                    if (BuildConfig.INTERNAL_TESTING) onPreservedSources(listOf(latest))
                    return@withContext destination
                }
                copyIncidentWithSidecar(latest, destination)
                if (BuildConfig.INTERNAL_TESTING) onPreservedSources(listOf(latest))
                return@withContext destination
            }

            val toMerge = allCompleted.takeLast(2)
            if (toMerge.size == 2) {
                val mergedTmp = File(incidentsDir, "merged_tmp_${System.currentTimeMillis()}.mp4")
                val mergedOk = if (BuildConfig.INTERNAL_TESTING) {
                    try {
                        mergeMp4Segments(toMerge, mergedTmp)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Log.w(TAG, "Could not merge ring segments; using latest segment.", error)
                        false
                    }
                } else runCatching { mergeMp4Segments(toMerge, mergedTmp) }.getOrDefault(false)
                if (mergedOk && mergedTmp.exists() && mergedTmp.length() > 1024L) {
                    val totalDurMs = readDurationMs(mergedTmp)
                    val trimStartUs = ((totalDurMs - targetDurationMs).coerceAtLeast(0L)) * 1000L
                    val trimmed = VideoClipTrimmer.trimSubClip(mergedTmp, destination, trimStartUs, totalDurMs * 1000L)
                    if (trimmed) {
                        mergedTmp.delete()
                        logNoVerifiedFrameTelemetry()
                        if (BuildConfig.INTERNAL_TESTING) onPreservedSources(toMerge)
                        return@withContext destination
                    }
                    val renamed = mergedTmp.renameTo(destination)
                    if (BuildConfig.INTERNAL_TESTING) {
                        check(renamed) { "Could not finalize merged event recording." }
                        TelemetrySidecarStore.sidecarFileFor(destination).delete()
                        onPreservedSources(toMerge)
                    }
                    logNoVerifiedFrameTelemetry()
                    return@withContext destination
                }
                if (mergedTmp.exists()) mergedTmp.delete()
            }

            copyIncidentWithSidecar(latest, destination)
            if (BuildConfig.INTERNAL_TESTING) onPreservedSources(listOf(latest))
            destination
        }

    private fun copyIncidentWithSidecar(source: File, destination: File) {
        source.copyTo(destination, overwrite = true)
        if (!BuildConfig.INTERNAL_TESTING) return
        val sourceSidecar = TelemetrySidecarStore.sidecarFileFor(source)
        val destinationSidecar = TelemetrySidecarStore.sidecarFileFor(destination)
        if (sourceSidecar.isFile) {
            sourceSidecar.copyTo(destinationSidecar, overwrite = true)
        } else {
            destinationSidecar.delete()
        }
    }

    private fun logNoVerifiedFrameTelemetry() {
        if (BuildConfig.INTERNAL_TESTING) {
            Log.i(TAG, "Merged incident clip has no verified frame telemetry; sidecar omitted.")
        }
    }

    suspend fun importExternalVideo(sourceUri: Uri): File = withContext(Dispatchers.IO) {
        val destination = File(incidentsDir, "imported_${System.currentTimeMillis()}.mp4")
        context.contentResolver.openInputStream(sourceUri)?.use { input ->
            FileOutputStream(destination).use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        } ?: throw IllegalStateException("Unable to open selected video URI.")

        if (!destination.exists() || destination.length() == 0L) {
            throw IllegalStateException("Imported video clip is empty.")
        }
        destination
    }

    fun clearAllBufferSegments() {
        bufferDir.listFiles()?.forEach { it.delete() }
        completedSegments.clear()
    }

    private fun deleteChunkAndSidecars(mp4: File) {
        if (BuildConfig.INTERNAL_TESTING) {
            val hold = InternalEventRetention.markerFor(mp4)
            if (hold.exists() && !hold.delete()) Log.w(TAG, "Could not delete event-retention marker.")
        }
        runCatching { mp4.delete() }
        runCatching { TelemetrySidecarStore.sidecarFileFor(mp4).delete() }
        runCatching { TelemetrySidecarStore.scannedMarkerFor(mp4).delete() }
        if (BuildConfig.INTERNAL_TESTING) {
            val marker = InternalScanFailureStore.markerFor(mp4)
            if (marker.exists() && !marker.delete()) Log.w(TAG, "Could not delete scan-failure marker.")
        }
    }

    private fun readDurationMs(file: File): Long {
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun mergeMp4Segments(segments: List<File>, outputFile: File): Boolean {
        var muxer: MediaMuxer? = null
        try {
            val firstExtractor = MediaExtractor()
            firstExtractor.setDataSource(segments.first().absolutePath)
            val videoTrackIndex = findTrack(firstExtractor, "video/")
            if (videoTrackIndex < 0) {
                firstExtractor.release()
                return false
            }
            val videoFormat = firstExtractor.getTrackFormat(videoTrackIndex)
            val expectedWidth = if (videoFormat.containsKey(MediaFormat.KEY_WIDTH)) videoFormat.getInteger(MediaFormat.KEY_WIDTH) else -1
            val expectedHeight = if (videoFormat.containsKey(MediaFormat.KEY_HEIGHT)) videoFormat.getInteger(MediaFormat.KEY_HEIGHT) else -1
            val rotation = if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                videoFormat.getInteger(MediaFormat.KEY_ROTATION)
            } else {
                0
            }
            firstExtractor.release()

            // Guard: Never merge segments whose orientation or dimensions changed (e.g., portrait -> landscape)!
            for (seg in segments.drop(1)) {
                val checkEx = MediaExtractor()
                val matches = try {
                    checkEx.setDataSource(seg.absolutePath)
                    val vIdx = findTrack(checkEx, "video/")
                    if (vIdx < 0) {
                        false
                    } else {
                        val fmt = checkEx.getTrackFormat(vIdx)
                        val w = if (fmt.containsKey(MediaFormat.KEY_WIDTH)) fmt.getInteger(MediaFormat.KEY_WIDTH) else -1
                        val h = if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) fmt.getInteger(MediaFormat.KEY_HEIGHT) else -1
                        val r = if (fmt.containsKey(MediaFormat.KEY_ROTATION)) fmt.getInteger(MediaFormat.KEY_ROTATION) else 0
                        w == expectedWidth && h == expectedHeight && r == rotation
                    }
                } catch (error: Throwable) {
                    if (BuildConfig.INTERNAL_TESTING &&
                        (error is CancellationException || error is Error)
                    ) throw error
                    false
                } finally {
                    runCatching { checkEx.release() }
                }
                if (!matches) return false
            }

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (rotation != 0) muxer.setOrientationHint(rotation)
            val outVideoTrack = muxer.addTrack(videoFormat)
            muxer.start()

            val buffer = ByteBuffer.allocate(1024 * 1024)
            val bufferInfo = MediaCodec.BufferInfo()
            var ptsOffsetUs = 0L

            for (segment in segments) {
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(segment.absolutePath)
                    val trackIdx = findTrack(extractor, "video/")
                    if (trackIdx < 0) continue
                    extractor.selectTrack(trackIdx)

                    var segmentFirstPts = -1L
                    var segmentLastPts = 0L

                    while (true) {
                        val sampleSize = extractor.readSampleData(buffer, 0)
                        if (sampleSize < 0) break

                        val sampleTime = extractor.sampleTime
                        if (segmentFirstPts < 0L) segmentFirstPts = sampleTime
                        val relativePts = (sampleTime - segmentFirstPts).coerceAtLeast(0L)
                        val adjustedPts = ptsOffsetUs + relativePts

                        bufferInfo.offset = 0
                        bufferInfo.size = sampleSize
                        bufferInfo.presentationTimeUs = adjustedPts
                        bufferInfo.flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                            MediaCodec.BUFFER_FLAG_KEY_FRAME
                        } else {
                            0
                        }

                        muxer.writeSampleData(outVideoTrack, buffer, bufferInfo)
                        segmentLastPts = adjustedPts
                        extractor.advance()
                    }
                    ptsOffsetUs = segmentLastPts + 33_333L
                } finally {
                    extractor.release()
                }
            }

            muxer.stop()
            return true
        } finally {
            runCatching { muxer?.release() }
        }
    }

    private fun findTrack(extractor: MediaExtractor, mimePrefix: String): Int {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(mimePrefix)) return i
        }
        return -1
    }

}
