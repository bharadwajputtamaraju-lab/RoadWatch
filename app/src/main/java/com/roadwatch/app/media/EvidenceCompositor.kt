package com.roadwatch.app.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.roadwatch.app.BuildConfig
import com.roadwatch.app.domain.model.TelemetrySnapshot
import com.roadwatch.app.domain.report.ReportFormatter
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Renders the unified Evidence Composite JPEG:
 * - Main area: Full wide-angle video frame with green plate box (+ cyan face box if visible)
 * - Bottom-right inset deck: 2.5x zoomed Plate crop + Driver/Rider Face crop (when detected)
 * - Bottom banner: Dark telemetry strip stamped with Plate Number, Date & Time (IST),
 *   GPS Lat/Long, and Location Name
 * Also exports standalone zoomed Plate & Face JPEGs for grouped WhatsApp reporting.
 */
class EvidenceCompositor(private val context: Context) {

    fun createCompositeBitmap(
        sourceFrame: Bitmap,
        plateNumber: String,
        plateBox: Rect?,
        telemetry: TelemetrySnapshot,
        faceCropBitmap: Bitmap? = null,
        faceBoxInMainFrame: Rect? = null,
        targetBoxLabel: String = "",
        zoomInsetTitle: String = "PLATE ZOOM (2.5x)"
    ): Bitmap {
        val frameWidth = sourceFrame.width.coerceAtLeast(640)
        val frameHeight = sourceFrame.height.coerceAtLeast(360)
        val scaledFrame = if (sourceFrame.width == frameWidth && sourceFrame.height == frameHeight) {
            sourceFrame
        } else {
            Bitmap.createScaledBitmap(sourceFrame, frameWidth, frameHeight, true)
        }

        val scaleX = frameWidth.toFloat() / sourceFrame.width.toFloat()
        val scaleY = frameHeight.toFloat() / sourceFrame.height.toFloat()

        fun scaleRect(rect: Rect?): Rect? = rect?.let { r ->
            Rect(
                (r.left * scaleX).roundToInt().coerceIn(0, frameWidth - 1),
                (r.top * scaleY).roundToInt().coerceIn(0, frameHeight - 1),
                (r.right * scaleX).roundToInt().coerceIn(1, frameWidth),
                (r.bottom * scaleY).roundToInt().coerceIn(1, frameHeight)
            ).takeIf { it.width() > 4 && it.height() > 4 }
        }

        val scaledPlateBox = scaleRect(plateBox)
        val scaledFaceBox = scaleRect(faceBoxInMainFrame)

        val bannerHeight = (frameHeight * 0.22f).roundToInt().coerceIn(148, 260)
        val outputBitmap = Bitmap.createBitmap(
            frameWidth,
            frameHeight + bannerHeight,
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(outputBitmap)

        // 1. Main video frame
        canvas.drawBitmap(scaledFrame, 0f, 0f, null)

        // 2. Top-left RoadWatch watermark badge
        drawHeaderBadge(canvas, frameWidth, telemetry)

        // 3. Bounding boxes in main frame
        if (scaledFaceBox != null) {
            drawLabeledBox(
                canvas = canvas,
                box = scaledFaceBox,
                label = "FACE",
                strokeColor = Color.rgb(56, 189, 248),
                frameWidth = frameWidth
            )
        }

        var plateInsetLeft = frameWidth
        if (scaledPlateBox != null) {
            drawLabeledBox(
                canvas = canvas,
                box = scaledPlateBox,
                label = targetBoxLabel.ifBlank { plateNumber.ifBlank { "PLATE" } },
                strokeColor = Color.rgb(0, 230, 118),
                frameWidth = frameWidth
            )
            plateInsetLeft = drawZoomedPlateInset(
                canvas = canvas,
                frame = scaledFrame,
                plateBox = scaledPlateBox,
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                insetTitle = zoomInsetTitle
            )
        }

        // 4. Optional Driver/Rider Face inset to the left of the plate inset (or bottom-right if no plate)
        if (faceCropBitmap != null) {
            drawFaceInset(
                canvas = canvas,
                faceCrop = faceCropBitmap,
                anchorRightX = if (scaledPlateBox != null) plateInsetLeft - 18 else frameWidth - (frameWidth * 0.025f).roundToInt(),
                frameWidth = frameWidth,
                frameHeight = frameHeight
            )
        }

        // 5. Bottom dark telemetry banner
        drawTelemetryBanner(
            canvas = canvas,
            bannerTop = frameHeight.toFloat(),
            width = frameWidth.toFloat(),
            bannerHeight = bannerHeight.toFloat(),
            plateNumber = plateNumber,
            telemetry = telemetry
        )

        if (scaledFrame !== sourceFrame) {
            scaledFrame.recycle()
        }

        return outputBitmap
    }

    /**
     * Crops and upscales a plate or face region into a crisp standalone JPEG for grouped evidence dispatch.
     */
    fun extractAndSaveCrop(
        sourceFrame: Bitmap,
        box: Rect,
        outputFile: File,
        paddingRatioX: Float = 0.2f,
        paddingRatioY: Float = 0.25f,
        zoomFactor: Float = 2.5f
    ): Bitmap? {
        val padX = (box.width() * paddingRatioX).roundToInt().coerceAtLeast(10)
        val padY = (box.height() * paddingRatioY).roundToInt().coerceAtLeast(10)
        val left = (box.left - padX).coerceIn(0, sourceFrame.width - 2)
        val top = (box.top - padY).coerceIn(0, sourceFrame.height - 2)
        val right = (box.right + padX).coerceIn(left + 1, sourceFrame.width)
        val bottom = (box.bottom + padY).coerceIn(top + 1, sourceFrame.height)
        val w = right - left
        val h = bottom - top
        if (w <= 4 || h <= 4) return null

        val rawCrop = Bitmap.createBitmap(sourceFrame, left, top, w, h)
        val targetW = (w * zoomFactor).roundToInt().coerceIn(220, 900)
        val targetH = ((targetW.toFloat() / w.toFloat()) * h).roundToInt().coerceIn(80, 900)
        val scaled = Bitmap.createScaledBitmap(rawCrop, targetW, targetH, true)
        if (scaled !== rawCrop) rawCrop.recycle()

        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }
        return scaled
    }

    fun saveCompositeToFile(
        composite: Bitmap,
        outputFile: File,
        alsoExportToGallery: Boolean = true,
        telemetry: TelemetrySnapshot? = null,
        plateNumber: String = ""
    ): Pair<File, String> {
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { out ->
            composite.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }

        // Bake real GPS EXIF coordinates, heading, and IST timestamp directly into the JPEG header
        if (telemetry != null) {
            writeExifTelemetry(outputFile, telemetry, plateNumber)
        }

        var exportedUri = ""
        if (alsoExportToGallery && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val nowMs = telemetry?.timestampMillis?.takeIf { it > 0L } ?: System.currentTimeMillis()
            val nowSec = nowMs / 1000L
            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, outputFile.name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        "${Environment.DIRECTORY_DCIM}/${if (BuildConfig.INTERNAL_TESTING) "RoadWatch Internal" else "RoadWatch"}"
                    )
                    put(MediaStore.Images.Media.DATE_TAKEN, nowMs)
                    put(MediaStore.Images.Media.DATE_ADDED, nowSec)
                    put(MediaStore.Images.Media.DATE_MODIFIED, nowSec)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { stream ->
                        // Copy EXIF-stamped file bytes directly so Photos preserves exact GPS EXIF
                        outputFile.inputStream().use { input -> input.copyTo(stream) }
                    }
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    exportedUri = uri.toString()
                }
            }
        }

        return outputFile to exportedUri
    }

    private fun writeExifTelemetry(file: File, telemetry: TelemetrySnapshot, plateNumber: String) {
        runCatching {
            val exif = ExifInterface(file.absolutePath)
            if (telemetry.hasLocationFix ||
                (!BuildConfig.INTERNAL_TESTING && (telemetry.latitude != 0.0 || telemetry.longitude != 0.0))
            ) {
                exif.setLatLong(telemetry.latitude, telemetry.longitude)
            }
            if (telemetry.hasBearing) {
                val deg = (((telemetry.bearingDegrees % 360f) + 360f) % 360f)
                exif.setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION_REF, "T")
                exif.setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION, "${(deg * 10).roundToInt()}/10")
            }
            val exifDate = Instant.ofEpochMilli(telemetry.timestampMillis)
                .atZone(ReportFormatter.IST_ZONE)
                .format(DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US))
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, exifDate)
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+05:30")
            exif.setAttribute(
                ExifInterface.TAG_IMAGE_DESCRIPTION,
                if (BuildConfig.INTERNAL_TESTING) {
                    "RoadWatch Internal | Unreviewed OCR plate: ${plateNumber.ifBlank { "UNREADABLE" }} | Time/location sampled, not enforcement evidence"
                } else "RoadWatch Evidence | Plate: ${plateNumber.ifBlank { "UNREADABLE" }} | ${telemetry.roadSideReference}"
            )
            exif.saveAttributes()
        }
    }

    private fun drawHeaderBadge(canvas: Canvas, frameWidth: Int, telemetry: TelemetrySnapshot) {
        val margin = frameWidth * 0.02f
        val textSize = (frameWidth * 0.02f).coerceIn(18f, 34f)
        val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(185, 9, 13, 20)
            style = Paint.Style.FILL
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0, 230, 118)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            this.textSize = textSize
        }

        val speedText = if (BuildConfig.INTERNAL_TESTING) {
            " | SPEED NOT VERIFIED"
        } else if (telemetry.speedKmh > 0.5f) {
            " | ${telemetry.speedKmh.roundToInt()} KM/H"
        } else {
            ""
        }
        val sideShort = telemetry.roadSideReference.takeIf { it.isNotBlank() && !BuildConfig.INTERNAL_TESTING }
            ?.let { " | $it" }.orEmpty()
        val label = "${if (BuildConfig.INTERNAL_TESTING) "ROADWATCH INTERNAL - UNREVIEWED" else "ROADWATCH"}$speedText$sideShort"
        val textWidth = textPaint.measureText(label)
        val rect = RectF(
            margin,
            margin,
            margin + textWidth + textSize * 1.4f,
            margin + textSize * 2.0f
        )
        canvas.drawRoundRect(rect, 10f, 10f, badgePaint)
        canvas.drawText(
            label,
            rect.left + textSize * 0.7f,
            rect.top + textSize * 1.35f,
            textPaint
        )
    }

    private fun drawLabeledBox(
        canvas: Canvas,
        box: Rect,
        label: String,
        strokeColor: Int,
        frameWidth: Int
    ) {
        val strokeWidth = (frameWidth * 0.0045f).coerceIn(4f, 9f)
        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = strokeColor
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
        }

        val pad = (strokeWidth * 1.6f).roundToInt()
        val expanded = RectF(
            max(0f, (box.left - pad).toFloat()),
            max(0f, (box.top - pad).toFloat()),
            min(frameWidth.toFloat(), (box.right + pad).toFloat()),
            (box.bottom + pad).toFloat()
        )
        canvas.drawRoundRect(expanded, 8f, 8f, boxPaint)

        val tagTextSize = (frameWidth * 0.019f).coerceIn(16f, 30f)
        val tagBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = strokeColor
            style = Paint.Style.FILL
        }
        val tagTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(9, 13, 20)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = tagTextSize
        }

        val tagWidth = tagTextPaint.measureText(label) + tagTextSize * 1.0f
        val tagHeight = tagTextSize * 1.45f
        val tagTop = max(4f, expanded.top - tagHeight - 4f)
        val tagRect = RectF(expanded.left, tagTop, expanded.left + tagWidth, tagTop + tagHeight)
        canvas.drawRoundRect(tagRect, 6f, 6f, tagBgPaint)
        canvas.drawText(
            label,
            tagRect.left + tagTextSize * 0.5f,
            tagRect.bottom - tagTextSize * 0.35f,
            tagTextPaint
        )
    }

    private fun drawZoomedPlateInset(
        canvas: Canvas,
        frame: Bitmap,
        plateBox: Rect,
        frameWidth: Int,
        frameHeight: Int,
        insetTitle: String = "PLATE ZOOM (2.5x)"
    ): Int {
        val padX = (plateBox.width() * 0.16f).roundToInt().coerceAtLeast(8)
        val padY = (plateBox.height() * 0.25f).roundToInt().coerceAtLeast(8)

        val cropLeft = (plateBox.left - padX).coerceIn(0, frameWidth - 2)
        val cropTop = (plateBox.top - padY).coerceIn(0, frameHeight - 2)
        val cropRight = (plateBox.right + padX).coerceIn(cropLeft + 1, frameWidth)
        val cropBottom = (plateBox.bottom + padY).coerceIn(cropTop + 1, frameHeight)
        val cropW = cropRight - cropLeft
        val cropH = cropBottom - cropTop
        if (cropW <= 2 || cropH <= 2) return frameWidth

        val maxInsetWidth = (frameWidth * 0.40f).roundToInt()
        val maxInsetHeight = (frameHeight * 0.25f).roundToInt()
        val desiredWidth = (cropW * 2.5f).roundToInt().coerceAtLeast((frameWidth * 0.22f).roundToInt())
        val desiredHeight = (cropH * 2.5f).roundToInt().coerceAtLeast((frameHeight * 0.10f).roundToInt())

        val scaleFactor = min(
            1f,
            min(
                maxInsetWidth.toFloat() / desiredWidth.toFloat(),
                maxInsetHeight.toFloat() / desiredHeight.toFloat()
            )
        )
        val insetW = (desiredWidth * scaleFactor).roundToInt().coerceAtLeast(120)
        val insetH = (desiredHeight * scaleFactor).roundToInt().coerceAtLeast(48)

        val margin = (frameWidth * 0.025f).roundToInt().coerceAtLeast(16)
        val headerH = (frameWidth * 0.025f).roundToInt().coerceIn(22, 36)
        val destLeft = (frameWidth - margin - insetW).coerceAtLeast(margin)
        val destTop = (frameHeight - margin - insetH).coerceAtLeast(margin + headerH)

        val cardRect = RectF(
            (destLeft - 6).toFloat(),
            (destTop - headerH - 6).toFloat(),
            (destLeft + insetW + 6).toFloat(),
            (destTop + insetH + 6).toFloat()
        )
        val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(232, 9, 13, 20)
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0, 230, 118)
            style = Paint.Style.STROKE
            strokeWidth = (frameWidth * 0.0035f).coerceIn(3f, 7f)
        }
        val headerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0, 230, 118)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = (headerH * 0.62f).coerceIn(13f, 22f)
        }

        canvas.drawRoundRect(cardRect, 12f, 12f, cardBgPaint)
        canvas.drawText(
            insetTitle,
            destLeft.toFloat(),
            destTop - (headerH * 0.25f),
            headerTextPaint
        )

        val srcRect = Rect(cropLeft, cropTop, cropRight, cropBottom)
        val dstRect = Rect(destLeft, destTop, destLeft + insetW, destTop + insetH)
        canvas.drawBitmap(frame, srcRect, dstRect, Paint(Paint.FILTER_BITMAP_FLAG))
        canvas.drawRoundRect(cardRect, 12f, 12f, borderPaint)
        return cardRect.left.roundToInt()
    }

    private fun drawFaceInset(
        canvas: Canvas,
        faceCrop: Bitmap,
        anchorRightX: Int,
        frameWidth: Int,
        frameHeight: Int
    ) {
        val insetSize = (frameHeight * 0.22f).roundToInt().coerceIn(88, 220)
        val margin = (frameWidth * 0.025f).roundToInt().coerceAtLeast(16)
        val headerH = (frameWidth * 0.025f).roundToInt().coerceIn(22, 36)

        val destRight = anchorRightX.coerceAtMost(frameWidth - margin)
        val destLeft = (destRight - insetSize).coerceAtLeast(margin)
        val actualW = (destRight - destLeft).coerceAtLeast(60)
        val destTop = (frameHeight - margin - actualW).coerceAtLeast(margin + headerH)

        val cardRect = RectF(
            (destLeft - 6).toFloat(),
            (destTop - headerH - 6).toFloat(),
            (destLeft + actualW + 6).toFloat(),
            (destTop + actualW + 6).toFloat()
        )
        val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(232, 9, 13, 20)
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(56, 189, 248)
            style = Paint.Style.STROKE
            strokeWidth = (frameWidth * 0.0035f).coerceIn(3f, 7f)
        }
        val headerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(56, 189, 248)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = (headerH * 0.58f).coerceIn(12f, 20f)
        }

        canvas.drawRoundRect(cardRect, 12f, 12f, cardBgPaint)
        canvas.drawText(
            "FACE CAPTURE",
            destLeft.toFloat(),
            destTop - (headerH * 0.25f),
            headerTextPaint
        )
        val dstRect = Rect(destLeft, destTop, destLeft + actualW, destTop + actualW)
        canvas.drawBitmap(faceCrop, null, dstRect, Paint(Paint.FILTER_BITMAP_FLAG))
        canvas.drawRoundRect(cardRect, 12f, 12f, borderPaint)
    }

    private fun drawTelemetryBanner(
        canvas: Canvas,
        bannerTop: Float,
        width: Float,
        bannerHeight: Float,
        plateNumber: String,
        telemetry: TelemetrySnapshot
    ) {
        val bgPaint = Paint().apply {
            color = Color.rgb(10, 14, 22)
            style = Paint.Style.FILL
        }
        canvas.drawRect(0f, bannerTop, width, bannerTop + bannerHeight, bgPaint)

        val accentPaint = Paint().apply {
            color = Color.rgb(0, 230, 118)
            style = Paint.Style.FILL
        }
        canvas.drawRect(0f, bannerTop, width, bannerTop + 5f, accentPaint)

        val paddingX = width * 0.03f
        val plateTextSize = (bannerHeight * 0.28f).coerceIn(28f, 54f)
        val metaTextSize = (bannerHeight * 0.165f).coerceIn(17f, 30f)

        val platePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0, 230, 118)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = plateTextSize
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(225, 233, 245)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            textSize = metaTextSize
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(156, 173, 198)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            textSize = metaTextSize * 0.92f
        }

        val displayPlate = plateNumber.trim().ifBlank { "UNREADABLE" }
        val timeIst = ReportFormatter.formatBannerTimestampIst(telemetry.timestampMillis)
        val (latStr, lngStr) = ReportFormatter.formatCoordinates(
            telemetry.latitude,
            telemetry.longitude
        )
        val gpsLine = if (BuildConfig.INTERNAL_TESTING && !telemetry.hasLocationFix) {
            "GPS: UNAVAILABLE   |   INCIDENT TIME (APPROX): $timeIst"
        } else "GPS: $latStr, $lngStr   |   TIME: $timeIst"
        val sideSuffix = telemetry.roadSideReference.takeIf { it.isNotBlank() && !BuildConfig.INTERNAL_TESTING }
            ?.let { " | $it" }.orEmpty()
        val locLine = "LOC: ${truncateToWidth(telemetry.address.ifBlank { "Location Unavailable" } + sideSuffix, labelPaint, width - paddingX * 2)}"

        val line1Y = bannerTop + bannerHeight * 0.34f
        val line2Y = bannerTop + bannerHeight * 0.63f
        val line3Y = bannerTop + bannerHeight * 0.87f

        canvas.drawText("PLATE: $displayPlate", paddingX, line1Y, platePaint)
        canvas.drawText(truncateToWidth(gpsLine, subPaint, width - paddingX * 2), paddingX, line2Y, subPaint)
        canvas.drawText(locLine, paddingX, line3Y, labelPaint)
    }

    private fun truncateToWidth(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 3 && paint.measureText("${text.substring(0, end)}...") > maxWidth) {
            end--
        }
        return "${text.substring(0, end)}..."
    }
}
