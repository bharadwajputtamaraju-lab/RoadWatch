package com.roadwatch.app.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.roadwatch.app.BuildConfig
import com.roadwatch.app.data.local.IncidentDao
import com.roadwatch.app.data.local.IncidentEntity
import com.roadwatch.app.domain.model.Incident
import com.roadwatch.app.domain.model.IncidentStatus
import com.roadwatch.app.domain.model.TriggerSource
import com.roadwatch.app.domain.model.ViolationType
import com.roadwatch.app.domain.telemetry.TelemetrySidecarStore
import com.roadwatch.app.media.PhotosVaultExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

internal data class RecoveredClipMeta(
    val timestampMillis: Long,
    val triggerSource: TriggerSource
)

class IncidentRepository(
    private val context: Context,
    private val dao: IncidentDao
) {
    private val recoveryMutex = Mutex()

    fun observeIncidents(): Flow<List<Incident>> =
        dao.observeAll().map { entities -> entities.map { it.toDomain() } }

    fun observeIncident(id: Long): Flow<Incident?> =
        dao.observeById(id).map { it?.toDomain() }

    suspend fun getIncident(id: Long): Incident? = dao.getById(id)?.toDomain()

    suspend fun hasIncidentVideoPath(path: String): Boolean = dao.existsByVideoPath(path)

    suspend fun saveIncident(incident: Incident): Long =
        dao.insert(IncidentEntity.fromDomain(incident))

    suspend fun updateIncident(incident: Incident) {
        dao.update(IncidentEntity.fromDomain(incident))
    }

    suspend fun updateIncidentDetails(
        id: Long,
        plateNumber: String,
        violationType: ViolationType,
        address: String? = null,
        status: IncidentStatus? = null,
        compositeImagePath: String? = null
    ) {
        val current = dao.getById(id) ?: return
        dao.update(
            current.copy(
                plateNumber = plateNumber.trim(),
                violationType = violationType.displayName,
                address = address?.trim()?.ifBlank { current.address } ?: current.address,
                status = status?.name ?: current.status,
                compositeImagePath = compositeImagePath ?: current.compositeImagePath
            )
        )
    }

    suspend fun markDispatched(id: Long) {
        val current = dao.getById(id) ?: return
        dao.update(current.copy(status = IncidentStatus.DISPATCHED.name))
    }

    suspend fun setProtected(id: Long, isProtected: Boolean) {
        dao.setProtected(id, isProtected)
    }

    suspend fun deleteIncident(id: Long) = withContext(Dispatchers.IO) {
        val entity = dao.getById(id)
        if (entity != null) {
            deleteAssociatedMedia(entity)
            dao.deleteById(id)
        }
    }

    /**
     * Backward-compatibility recovery engine:
     * Scans `filesDir/incidents/`, `cacheDir/imported_clips/`, and `cacheDir/incidents/` for any
     * previously recorded `.mp4` clips that exist on disk without a Room DB entry (for example, clips
     * locked on v1.0.2/v1.0.3 right before Geocoder.onError blocked DB insert), migrates any cache
     * clips to persistent `filesDir/incidents/`, generates a thumbnail, exports to Google Photos
     * (`DCIM/RoadWatch`), and inserts them into Room so the user can watch & report them immediately.
     */
    suspend fun recoverOrphanedIncidentFiles(
        photosVaultExporter: PhotosVaultExporter,
        retentionDays: Int
    ): Int = recoveryMutex.withLock {
        withContext(Dispatchers.IO) {
            val incidentsDir = File(context.filesDir, "incidents").apply { mkdirs() }
            val existingPaths = dao.getAllVideoPaths()
            val trackedAbsolutePaths = existingPaths
                .filter { it.isNotBlank() }
                .map { File(it).absolutePath }
                .toHashSet()
            val trackedNames = existingPaths
                .filter { it.isNotBlank() }
                .map { File(it).name }
                .toHashSet()

            val candidateDirs = listOf(
                incidentsDir,
                File(context.cacheDir, "imported_clips"),
                File(context.cacheDir, "incidents")
            ).filter { it.exists() && it.isDirectory }

            val cutoffMillis = if (retentionDays > 0) {
                System.currentTimeMillis() - TimeUnit.DAYS.toMillis(retentionDays.toLong())
            } else {
                0L
            }

            var recoveredCount = 0
            for (dir in candidateDirs) {
                val mp4s = dir.listFiles { f -> f.isFile && f.extension.equals("mp4", true) }
                    .orEmpty()
                    .filter { it.length() > 1024L }
                    .sortedBy { it.lastModified() }

                for (srcFile in mp4s) {
                    val meta = parseRecoveredClipMetadata(srcFile.name, srcFile.lastModified()) ?: continue
                    if (trackedAbsolutePaths.contains(srcFile.absolutePath) || trackedNames.contains(srcFile.name)) {
                        continue
                    }

                    // Move any cache-stored orphan into persistent filesDir/incidents so OS cache cleaner won't delete it
                    val targetFile = if (dir.absolutePath != incidentsDir.absolutePath) {
                        val dest = File(incidentsDir, srcFile.name)
                        runCatching {
                            if (!dest.exists()) {
                                if (!srcFile.renameTo(dest)) {
                                    srcFile.copyTo(dest, overwrite = true)
                                    if (dest.exists() && dest.length() >= srcFile.length()) {
                                        srcFile.delete()
                                    }
                                }
                            }
                            dest
                        }.getOrDefault(srcFile)
                    } else {
                        srcFile
                    }

                    if (trackedAbsolutePaths.contains(targetFile.absolutePath)) continue

                    val thumbPath = extractQuickThumbnail(targetFile, incidentsDir, meta.timestampMillis)
                    val exportedUri = photosVaultExporter.exportVideoToPhotos(targetFile)
                    // Protect recovered clips older than retention window so cleanup doesn't delete them before review
                    val protectFromImmediatePurge = cutoffMillis > 0L && meta.timestampMillis < cutoffMillis

                    val recoveredEntity = IncidentEntity(
                        plateNumber = "",
                        violationType = if (BuildConfig.INTERNAL_TESTING) {
                            ViolationType.UNREVIEWED.displayName
                        } else ViolationType.LANE_CUTTING.displayName,
                        status = IncidentStatus.PENDING_ANALYSIS.name,
                        triggerSource = meta.triggerSource.name,
                        timestampMillis = meta.timestampMillis,
                        latitude = 0.0,
                        longitude = 0.0,
                        address = "Recovered from Device Storage",
                        speedKmh = 0f,
                        roadSideReference = "Left Side (India LHT)",
                        compositeImagePath = thumbPath,
                        videoClipPath = targetFile.absolutePath,
                        mediaStoreVideoUri = exportedUri,
                        isPriorityAccident = false,
                        isProtected = protectFromImmediatePurge
                    )
                    dao.insert(recoveredEntity)
                    trackedAbsolutePaths.add(targetFile.absolutePath)
                    trackedNames.add(targetFile.name)
                    recoveredCount++
                }
            }
            recoveredCount
        }
    }

    suspend fun purgeExpiredIncidents(retentionDays: Int): Int = withContext(Dispatchers.IO) {
        if (retentionDays <= 0) return@withContext 0
        val cutoffMillis = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(retentionDays.toLong())
        val expired = dao.getOlderThan(cutoffMillis)
        expired.forEach { entity ->
            deleteAssociatedMedia(entity)
        }
        dao.deleteOlderThan(cutoffMillis)
    }

    suspend fun calculateStorageBytes(): Long = withContext(Dispatchers.IO) {
        val incidentsDir = File(context.filesDir, "incidents")
        val bufferDir = File(context.filesDir, "rolling_buffer")
        val legacyBufferDir = File(context.cacheDir, "rolling_buffer")
        dirSize(incidentsDir) + dirSize(bufferDir) + dirSize(legacyBufferDir)
    }

    private fun extractQuickThumbnail(videoFile: File, incidentsDir: File, stamp: Long): String {
        val thumbFile = File(incidentsDir, "thumb_recovered_$stamp.jpg")
        if (thumbFile.exists() && thumbFile.length() > 512L) return thumbFile.absolutePath
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(videoFile.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(1_000L) ?: 1_000L
            val frame = retriever.getFrameAtTime(durationMs * 500L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return ""
            FileOutputStream(thumbFile).use { out ->
                frame.compress(Bitmap.CompressFormat.JPEG, 80, out)
            }
            frame.recycle()
            thumbFile.absolutePath
        } catch (_: Throwable) {
            ""
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun deleteAssociatedMedia(entity: IncidentEntity) {
        deleteFileSafely(entity.compositeImagePath)
        deleteFileSafely(entity.plateCropPath)
        deleteFileSafely(entity.faceCropPath)
        deleteFileSafely(entity.videoClipPath)
        deleteFileSafely(entity.sourceFramePath)
        if (BuildConfig.INTERNAL_TESTING && entity.videoClipPath.isNotBlank()) {
            deleteFileSafely(TelemetrySidecarStore.sidecarFileFor(File(entity.videoClipPath)).absolutePath)
        }
        deleteMediaStoreUriSafely(entity.mediaStoreVideoUri)
        deleteMediaStoreUriSafely(entity.mediaStoreImageUri)
    }

    private fun deleteMediaStoreUriSafely(uriString: String) {
        if (uriString.isBlank()) return
        runCatching {
            context.contentResolver.delete(Uri.parse(uriString), null, null)
        }
    }

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun deleteFileSafely(path: String) {
        if (path.isBlank()) return
        runCatching {
            val file = File(path)
            if (file.exists()) file.delete()
        }
    }

    companion object {
        private val EPOCH_REGEX = Regex("(\\d{13})")

        internal fun parseRecoveredClipMetadata(
            fileName: String,
            fallbackLastModified: Long
        ): RecoveredClipMeta? {
            if (!fileName.endsWith(".mp4", ignoreCase = true)) return null
            if (fileName.startsWith("merged_tmp_", ignoreCase = true)) return null

            val parsedEpoch = EPOCH_REGEX.find(fileName)?.groupValues?.getOrNull(1)?.toLongOrNull()
            val timestamp = parsedEpoch?.takeIf { it > 1_500_000_000_000L }
                ?: fallbackLastModified.takeIf { it > 1_500_000_000_000L }
                ?: System.currentTimeMillis()

            val trigger = when {
                fileName.startsWith("imported_", ignoreCase = true) -> TriggerSource.IMPORTED
                fileName.startsWith("ring_clip_", ignoreCase = true) -> TriggerSource.AUTO_ROAD_VIOLATION
                else -> TriggerSource.MANUAL
            }
            return RecoveredClipMeta(timestampMillis = timestamp, triggerSource = trigger)
        }
    }
}
