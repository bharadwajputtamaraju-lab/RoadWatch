package com.roadwatch.app.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * Losslessly trims a 25–30 second violation sub-clip out of a 2-minute ring buffer MP4 chunk
 * using hardware-free MediaExtractor + MediaMuxer (fast, zero re-encoding quality loss).
 */
object VideoClipTrimmer {

    fun trimSubClip(
        sourceFile: File,
        destinationFile: File,
        startUs: Long,
        endUs: Long
    ): Boolean {
        if (!sourceFile.exists() || endUs <= startUs) return false
        destinationFile.parentFile?.mkdirs()

        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(sourceFile.absolutePath)
            var videoTrackIndex = -1
            var audioTrackIndex = -1
            var rotation = 0

            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && videoTrackIndex < 0) {
                    videoTrackIndex = i
                    if (format.containsKey(MediaFormat.KEY_ROTATION)) {
                        rotation = format.getInteger(MediaFormat.KEY_ROTATION)
                    }
                } else if (mime.startsWith("audio/") && audioTrackIndex < 0) {
                    audioTrackIndex = i
                }
            }

            if (videoTrackIndex < 0) return false

            muxer = MediaMuxer(destinationFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (rotation != 0) muxer.setOrientationHint(rotation)

            val trackMap = HashMap<Int, Int>()
            extractor.selectTrack(videoTrackIndex)
            trackMap[videoTrackIndex] = muxer.addTrack(extractor.getTrackFormat(videoTrackIndex))

            if (audioTrackIndex >= 0) {
                extractor.selectTrack(audioTrackIndex)
                trackMap[audioTrackIndex] = muxer.addTrack(extractor.getTrackFormat(audioTrackIndex))
            }

            muxer.start()

            val clampedStartUs = startUs.coerceAtLeast(0L)
            extractor.seekTo(clampedStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val buffer = ByteBuffer.allocate(1024 * 1024)
            val bufferInfo = MediaCodec.BufferInfo()
            var basePtsUs = -1L
            var framesWritten = 0

            while (true) {
                val trackIdx = extractor.sampleTrackIndex
                if (trackIdx < 0) break

                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break

                val sampleTime = extractor.sampleTime
                if (sampleTime > endUs) {
                    if (trackIdx == videoTrackIndex) break
                    extractor.advance()
                    continue
                }

                val outTrack = trackMap[trackIdx]
                if (outTrack != null) {
                    if (basePtsUs < 0L) basePtsUs = sampleTime
                    bufferInfo.offset = 0
                    bufferInfo.size = sampleSize
                    bufferInfo.presentationTimeUs = (sampleTime - basePtsUs).coerceAtLeast(0L)
                    bufferInfo.flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else {
                        0
                    }
                    muxer.writeSampleData(outTrack, buffer, bufferInfo)
                    if (trackIdx == videoTrackIndex) framesWritten++
                }
                extractor.advance()
            }

            muxer.stop()
            return framesWritten > 0 && destinationFile.exists() && destinationFile.length() > 1024L
        } catch (_: Throwable) {
            runCatching { if (destinationFile.exists()) destinationFile.delete() }
            return false
        } finally {
            runCatching { extractor.release() }
            runCatching { muxer?.release() }
        }
    }
}
