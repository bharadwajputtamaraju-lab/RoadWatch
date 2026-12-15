package com.roadwatch.app.dispatch

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.roadwatch.app.BuildConfig
import com.roadwatch.app.domain.model.ViolationType
import com.roadwatch.app.domain.report.ReportFormatter
import java.io.File

/**
 * Dispatches traffic violation evidence via WhatsApp using FileProvider URIs:
 * - Grouped Evidence Bundle (ACTION_SEND_MULTIPLE): Video + Composite + Plate Crop + Face Crop
 * - Evidence Composite Image only (ACTION_SEND image/jpeg)
 * - Trimmed MP4 Video Clip only (ACTION_SEND video/mp4)
 */
object WhatsAppDispatcher {

    private const val WHATSAPP_PACKAGE = "com.whatsapp"
    private const val WHATSAPP_BUSINESS_PACKAGE = "com.whatsapp.w4b"

    enum class DispatchTarget(val label: String) {
        WHATSAPP("WhatsApp"),
        WHATSAPP_BUSINESS("WhatsApp Business"),
        SYSTEM_CHOOSER("Share Sheet")
    }

    data class DispatchOutcome(
        val launched: Boolean,
        val target: DispatchTarget,
        val attachmentCount: Int = 0,
        val errorMessage: String? = null
    )

    /**
     * Combines all available grouped evidence items (Watermarked Composite + Plate Zoom +
     * Driver/Rider Face Photo + Pre/Post MP4 Video Clip) into a single WhatsApp multi-attachment report.
     */
    fun dispatchGroupedEvidenceBundle(
        context: Context,
        files: List<File>,
        violationType: ViolationType,
        plateNumber: String,
        timestampMillis: Long,
        address: String,
        latitude: Double,
        longitude: Double,
        targetPhoneNumber: String,
        roadSideReference: String = ""
    ): DispatchOutcome {
        if (BuildConfig.INTERNAL_TESTING) return internalDispatchBlocked()
        val existingFiles = files.filter { it.exists() && it.length() > 0L }.distinctBy { it.absolutePath }
        if (existingFiles.isEmpty()) {
            return DispatchOutcome(
                launched = false,
                target = DispatchTarget.SYSTEM_CHOOSER,
                errorMessage = "No evidence files found on device."
            )
        }

        val reportMessage = ReportFormatter.formatWhatsAppReport(
            violationType = violationType,
            plateNumber = plateNumber,
            timestampMillis = timestampMillis,
            address = address,
            latitude = latitude,
            longitude = longitude,
            roadSideReference = roadSideReference
        )

        if (existingFiles.size == 1) {
            val onlyFile = existingFiles.first()
            val mime = if (onlyFile.extension.equals("mp4", ignoreCase = true)) "video/mp4" else "image/jpeg"
            return dispatchSingleMedia(
                context = context,
                mediaFile = onlyFile,
                mimeType = mime,
                captionText = reportMessage,
                targetPhoneNumber = targetPhoneNumber,
                chooserTitle = "Dispatch Grouped Evidence"
            )
        }

        val uris = ArrayList<Uri>(existingFiles.size)
        for (file in existingFiles) {
            val uri = runCatching {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            }.getOrElse { ex ->
                return DispatchOutcome(
                    launched = false,
                    target = DispatchTarget.SYSTEM_CHOOSER,
                    errorMessage = "FileProvider error: ${ex.localizedMessage}"
                )
            }
            uris.add(uri)
        }

        val hasVideo = existingFiles.any { it.extension.equals("mp4", ignoreCase = true) }
        val mimeType = if (hasVideo) "*/*" else "image/jpeg"

        val clipData = ClipData.newUri(context.contentResolver, "RoadWatch Evidence Bundle", uris.first()).apply {
            for (i in 1 until uris.size) {
                addItem(ClipData.Item(uris[i]))
            }
        }

        val baseIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = mimeType
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_TEXT, reportMessage)
            this.clipData = clipData
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ReportFormatter.toWhatsAppJid(targetPhoneNumber)?.let { jid ->
                putExtra("jid", jid)
            }
        }

        return launchIntent(
            context = context,
            intent = baseIntent,
            uris = uris,
            chooserTitle = "Dispatch Grouped Evidence (${uris.size} items)"
        )
    }

    fun dispatchEvidenceImage(
        context: Context,
        compositeImageFile: File,
        violationType: ViolationType,
        plateNumber: String,
        timestampMillis: Long,
        address: String,
        latitude: Double,
        longitude: Double,
        targetPhoneNumber: String,
        roadSideReference: String = ""
    ): DispatchOutcome {
        if (BuildConfig.INTERNAL_TESTING) return internalDispatchBlocked()
        if (!compositeImageFile.exists()) {
            return DispatchOutcome(
                launched = false,
                target = DispatchTarget.SYSTEM_CHOOSER,
                errorMessage = "Evidence image file not found on device."
            )
        }

        val reportMessage = ReportFormatter.formatWhatsAppReport(
            violationType = violationType,
            plateNumber = plateNumber,
            timestampMillis = timestampMillis,
            address = address,
            latitude = latitude,
            longitude = longitude,
            roadSideReference = roadSideReference
        )

        return dispatchSingleMedia(
            context = context,
            mediaFile = compositeImageFile,
            mimeType = "image/jpeg",
            captionText = reportMessage,
            targetPhoneNumber = targetPhoneNumber,
            chooserTitle = "Dispatch Violation Evidence"
        )
    }

    fun dispatchVideoClip(
        context: Context,
        videoClipFile: File,
        violationType: ViolationType,
        plateNumber: String,
        timestampMillis: Long,
        address: String,
        latitude: Double,
        longitude: Double,
        targetPhoneNumber: String,
        roadSideReference: String = ""
    ): DispatchOutcome {
        if (BuildConfig.INTERNAL_TESTING) return internalDispatchBlocked()
        if (!videoClipFile.exists()) {
            return DispatchOutcome(
                launched = false,
                target = DispatchTarget.SYSTEM_CHOOSER,
                errorMessage = "Video clip file not found on device."
            )
        }

        val reportMessage = ReportFormatter.formatWhatsAppReport(
            violationType = violationType,
            plateNumber = plateNumber,
            timestampMillis = timestampMillis,
            address = address,
            latitude = latitude,
            longitude = longitude,
            roadSideReference = roadSideReference
        )

        return dispatchSingleMedia(
            context = context,
            mediaFile = videoClipFile,
            mimeType = "video/mp4",
            captionText = reportMessage,
            targetPhoneNumber = targetPhoneNumber,
            chooserTitle = "Share Dashcam Video Evidence"
        )
    }

    private fun internalDispatchBlocked() = DispatchOutcome(
        launched = false,
        target = DispatchTarget.SYSTEM_CHOOSER,
        errorMessage = "Reporting and external sharing are disabled in RoadWatch Internal."
    )

    private fun dispatchSingleMedia(
        context: Context,
        mediaFile: File,
        mimeType: String,
        captionText: String,
        targetPhoneNumber: String,
        chooserTitle: String
    ): DispatchOutcome {
        val uri: Uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", mediaFile)
        }.getOrElse { ex ->
            return DispatchOutcome(
                launched = false,
                target = DispatchTarget.SYSTEM_CHOOSER,
                errorMessage = "FileProvider error: ${ex.localizedMessage}"
            )
        }

        val baseIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, captionText)
            clipData = ClipData.newUri(context.contentResolver, "RoadWatch Evidence", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ReportFormatter.toWhatsAppJid(targetPhoneNumber)?.let { jid ->
                putExtra("jid", jid)
            }
        }

        return launchIntent(context, baseIntent, listOf(uri), chooserTitle)
    }

    private fun launchIntent(
        context: Context,
        intent: Intent,
        uris: List<Uri>,
        chooserTitle: String
    ): DispatchOutcome {
        val (targetPkg, targetEnum) = when {
            isPackageInstalled(context, WHATSAPP_PACKAGE) ->
                WHATSAPP_PACKAGE to DispatchTarget.WHATSAPP
            isPackageInstalled(context, WHATSAPP_BUSINESS_PACKAGE) ->
                WHATSAPP_BUSINESS_PACKAGE to DispatchTarget.WHATSAPP_BUSINESS
            else ->
                null to DispatchTarget.SYSTEM_CHOOSER
        }

        return runCatching {
            if (targetPkg != null) {
                uris.forEach { uri ->
                    context.grantUriPermission(targetPkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                intent.setPackage(targetPkg)
                context.startActivity(intent)
                DispatchOutcome(launched = true, target = targetEnum, attachmentCount = uris.size)
            } else {
                val chooser = Intent.createChooser(intent, chooserTitle).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(chooser)
                DispatchOutcome(launched = true, target = DispatchTarget.SYSTEM_CHOOSER, attachmentCount = uris.size)
            }
        }.getOrElse {
            runCatching {
                intent.setPackage(null)
                val chooser = Intent.createChooser(intent, chooserTitle).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(chooser)
                DispatchOutcome(launched = true, target = DispatchTarget.SYSTEM_CHOOSER, attachmentCount = uris.size)
            }.getOrElse { fallbackErr ->
                DispatchOutcome(
                    launched = false,
                    target = DispatchTarget.SYSTEM_CHOOSER,
                    errorMessage = fallbackErr.localizedMessage ?: "No compatible app found."
                )
            }
        }
    }

    private fun isPackageInstalled(context: Context, packageName: String): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, 0)
            }
            true
        }.getOrDefault(false)
    }
}
