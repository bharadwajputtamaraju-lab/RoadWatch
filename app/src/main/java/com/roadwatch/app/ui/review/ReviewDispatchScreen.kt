package com.roadwatch.app.ui.review

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.roadwatch.app.BuildConfig
import com.roadwatch.app.domain.model.AppSettings
import com.roadwatch.app.domain.model.IncidentStatus
import com.roadwatch.app.domain.model.ViolationType
import com.roadwatch.app.service.EmergencyVoiceAssistant
import com.roadwatch.app.ui.components.RoadWatchVideoPlayer
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ReviewDispatchScreen(
    viewModel: ReviewDispatchViewModel,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val colors = MaterialTheme.colorScheme

    LaunchedEffect(uiState.deleted) {
        if (uiState.deleted) onBack()
    }

    LaunchedEffect(uiState.feedbackMessage) {
        uiState.feedbackMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearFeedback()
        }
    }

    Scaffold(
        containerColor = colors.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Evidence Group & Dispatch", style = MaterialTheme.typography.titleLarge)
                        uiState.incident?.let { inc ->
                            val statusColor = when (inc.status) {
                                IncidentStatus.DISPATCHED -> colors.primary
                                IncidentStatus.PENDING_ANALYSIS -> colors.secondary
                                IncidentStatus.DRAFT -> colors.tertiary
                            }
                            Text(
                                text = "${inc.triggerSource.label} • ${inc.status.label}",
                                style = MaterialTheme.typography.labelMedium,
                                color = statusColor
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    uiState.incident?.let { inc ->
                        IconButton(onClick = viewModel::toggleProtected) {
                            Icon(
                                imageVector = if (inc.isProtected) Icons.Default.Lock else Icons.Default.LockOpen,
                                contentDescription = if (inc.isProtected) "Protected Clip" else "Protect Clip",
                                tint = if (inc.isProtected) colors.error else colors.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = colors.surface,
                    titleContentColor = colors.onSurface,
                    navigationIconContentColor = colors.onSurface,
                    actionIconContentColor = colors.onSurface
                )
            )
        }
    ) { innerPadding ->
        if (uiState.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = colors.primary)
            }
            return@Scaffold
        }

        val incident = uiState.incident
        if (incident == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                Text("Incident not found.", color = colors.onSurfaceVariant)
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (BuildConfig.INTERNAL_TESTING) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = colors.errorContainer),
                    border = BorderStroke(1.dp, colors.error)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "INTERNAL TESTING ONLY",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.onErrorContainer,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Not for speed measurement or enforcement. Review the original video; AI observations are unverified. Run analysis only while parked and the device is cool. WhatsApp and police reporting are disabled.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onErrorContainer
                        )
                    }
                }
            }
            // 0. Deferred ANPR + Face + Tier-2 Analysis Trigger Banner
            if (uiState.needsAnprAnalysis) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = colors.secondaryContainer),
                    border = BorderStroke(1.dp, colors.secondary.copy(alpha = 0.6f))
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = if (BuildConfig.INTERNAL_TESTING) "Saved Clip - Review Required" else "Saved to Photos (7-Day Auto-Delete Vault)",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.secondary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (BuildConfig.INTERNAL_TESTING) {
                                "Stop recording and disconnect Android Auto before extracting sampled plates. Keep the device cool. Face analysis is disabled; observations are unverified."
                            } else {
                                "Run on-device AI to extract the vehicle plate, crop any visible driver/rider face, classify the violation, and group everything with the video clip."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        if (uiState.isRunningDeferredAnpr) {
                            val prog = uiState.anprProgress
                            Text(
                                text = prog?.stageMessage ?: "Scanning plates, faces & motion...",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.primary
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            LinearProgressIndicator(
                                progress = {
                                    if (prog != null && prog.totalFrames > 0) {
                                        (prog.currentFrame.toFloat() / prog.totalFrames.toFloat()).coerceIn(0f, 1f)
                                    } else {
                                        0.1f
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                color = colors.primary,
                                trackColor = colors.outline
                            )
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = viewModel::runDeferredAnprAnalysis,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(if (BuildConfig.INTERNAL_TESTING) "Review Sampled Plates" else "Analyze Plate, Face & Violation")
                                }
                                OutlinedButton(
                                    onClick = viewModel::dismissAndDeleteIncident,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, colors.error.copy(alpha = 0.7f))
                                ) {
                                    Icon(
                                        Icons.Default.DeleteOutline,
                                        contentDescription = null,
                                        tint = colors.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 0B. Priority Accident Emergency Quick-Call Banner
            if (incident.isPriorityAccident || incident.isProtected) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = colors.errorContainer.copy(alpha = 0.65f)),
                    border = BorderStroke(1.dp, colors.error.copy(alpha = 0.7f))
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Lock, contentDescription = null, tint = colors.error, modifier = Modifier.size(18.dp))
                            Text(
                                text = if (incident.isPriorityAccident) {
                                    "Priority Accident • Protected from Auto-Delete"
                                } else {
                                    "Protected Clip • Exempt from 7-Day Auto-Delete"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = colors.onErrorContainer
                            )
                        }
                        if (incident.isPriorityAccident) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        EmergencyVoiceAssistant.placeEmergencyCall(
                                            context = context,
                                            phoneNumber = AppSettings.DEFAULT_EMERGENCY_HELPLINE
                                        )
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = colors.error)
                                ) {
                                    Icon(Icons.Default.Call, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("108", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                                OutlinedButton(
                                    onClick = {
                                        EmergencyVoiceAssistant.placeEmergencyCall(
                                            context = context,
                                            phoneNumber = AppSettings.SECONDARY_EMERGENCY_HELPLINE
                                        )
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text("112 ERSS", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                                OutlinedButton(
                                    onClick = {
                                        EmergencyVoiceAssistant.openCrashPinInMaps(
                                            context = context,
                                            latitude = incident.latitude,
                                            longitude = incident.longitude
                                        )
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Icon(Icons.Default.Map, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Maps", fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }

            // 1. Main Watermarked Evidence Composite / In-App Video Player Card
            val videoFile = remember(incident.videoClipPath) { File(incident.videoClipPath) }
            val hasPlayableVideo = incident.videoClipPath.isNotBlank() && videoFile.exists() && videoFile.length() > 1024L
            val imgFile = remember(uiState.compositeImagePath) { File(uiState.compositeImagePath) }
            val hasCompositeImage = uiState.compositeImagePath.isNotBlank() && imgFile.exists()
            var showVideoPlayer by remember(incident.id, hasCompositeImage) {
                mutableStateOf(!hasCompositeImage && hasPlayableVideo)
            }

            if (hasPlayableVideo) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = !showVideoPlayer,
                        onClick = { showVideoPlayer = false },
                        label = { Text("Evidence Photo") },
                        leadingIcon = { Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = showVideoPlayer,
                        onClick = { showVideoPlayer = true },
                        label = { Text("Watch Video Clip") },
                        leadingIcon = { Icon(Icons.Default.VideoFile, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = colors.surface),
                border = BorderStroke(1.dp, colors.outline)
            ) {
                if (showVideoPlayer && hasPlayableVideo) {
                    RoadWatchVideoPlayer(
                        videoFile = videoFile,
                        autoPlay = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 11f)
                            .background(Color.Black),
                        contentAlignment = Alignment.Center
                    ) {
                        if (hasCompositeImage) {
                            AsyncImage(
                                model = ImageRequest.Builder(context)
                                    .data(imgFile)
                                    .memoryCacheKey("${imgFile.absolutePath}_${uiState.imageVersion}")
                                    .diskCacheKey("${imgFile.absolutePath}_${uiState.imageVersion}")
                                    .crossfade(true)
                                    .build(),
                                contentDescription = "Watermarked Evidence Composite",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Text(
                                text = if (hasPlayableVideo) {
                                    "Tap 'Watch Video Clip' above or run analysis"
                                } else {
                                    "Run analysis to render composite evidence"
                                },
                                color = Color.LightGray
                            )
                        }

                        if (uiState.isUpdatingComposite) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color(0x99000000)),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = colors.primary)
                            }
                        }
                    }
                }
            }

            // 2. Grouped Evidence Assets Strip (Plate Zoom + Driver/Rider Face + Video Clip)
            if (!uiState.needsAnprAnalysis) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = colors.surface),
                    border = BorderStroke(1.dp, colors.outline)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "Grouped Evidence Bundle (${uiState.groupedFiles.size} items ready)",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.onSurface
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            EvidenceAssetTile(
                                label = "Plate Zoom",
                                filePath = incident.plateCropPath,
                                fallbackIcon = Icons.Default.Image,
                                accentColor = colors.primary,
                                modifier = Modifier.weight(1f)
                            )
                            EvidenceAssetTile(
                                label = if (incident.faceCropPath.isNotBlank()) "Face Found" else "No Face",
                                filePath = incident.faceCropPath,
                                fallbackIcon = Icons.Default.Face,
                                accentColor = colors.secondary,
                                modifier = Modifier.weight(1f)
                            )
                            EvidenceAssetTile(
                                label = if (hasPlayableVideo) "Play MP4" else "No Video",
                                filePath = "",
                                fallbackIcon = Icons.Default.VideoFile,
                                accentColor = colors.tertiary,
                                isReady = hasPlayableVideo,
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable(enabled = hasPlayableVideo) { showVideoPlayer = true }
                            )
                        }
                    }
                }
            }

            // 3. Tier-2 AI Violation Suggestion Banner (when available)
            if (incident.aiViolationReason.isNotBlank()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = colors.primaryContainer.copy(alpha = 0.45f)),
                    border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (BuildConfig.INTERNAL_TESTING) {
                                    "Unverified AI observation"
                                } else {
                                    "Suggested Violation (${incident.aiConfidencePercent}% match)"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.primary
                            )
                            Text(
                                text = incident.aiViolationReason,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurface
                            )
                        }
                    }
                }
            }

            // 4. Editable Vehicle Number + Location (Offline Resilient)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = colors.surface),
                border = BorderStroke(1.dp, colors.outline)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Vehicle Number & Location",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.onSurface
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (uiState.isPlateFormatValid) Icons.Default.CheckCircle else Icons.Default.Warning,
                                contentDescription = null,
                                tint = if (uiState.isPlateFormatValid) colors.primary else colors.tertiary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (uiState.isPlateFormatValid) "Valid IN Format" else "Verify Manually",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (uiState.isPlateFormatValid) colors.primary else colors.tertiary
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = uiState.editedPlate,
                            onValueChange = viewModel::onPlateChanged,
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            label = { Text("Vehicle Plate") },
                            placeholder = { Text("KA 01 AB 1234 / 22 BH 1234 AA") },
                            leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                            textStyle = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            ),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters)
                        )
                        OutlinedButton(
                            onClick = viewModel::restampCompositeWithCurrentEdits,
                            enabled = !uiState.isUpdatingComposite && !uiState.needsAnprAnalysis,
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Re-stamp", modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Stamp")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = uiState.editedAddress,
                            onValueChange = viewModel::onAddressChanged,
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            label = { Text("Location / Landmark (Editable Offline)") },
                            leadingIcon = { Icon(Icons.Default.LocationOn, contentDescription = null) }
                        )
                        OutlinedButton(
                            onClick = viewModel::resolveOfflineAddressNow,
                            enabled = !uiState.isResolvingAddress,
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(if (uiState.isResolvingAddress) "..." else "Lookup")
                        }
                    }
                }
            }

            // 5. Violation Type Selector Chips
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = colors.surface),
                border = BorderStroke(1.dp, colors.outline)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Violation Type",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ViolationType.entries.filter {
                            BuildConfig.INTERNAL_TESTING || it != ViolationType.UNREVIEWED
                        }.forEach { type ->
                            val selected = uiState.selectedViolation == type
                            FilterChip(
                                selected = selected,
                                onClick = { viewModel.onViolationSelected(type) },
                                label = { Text(type.displayName) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = colors.primary,
                                    selectedLabelColor = colors.onPrimary,
                                    containerColor = colors.surfaceVariant,
                                    labelColor = colors.onSurface
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = selected,
                                    borderColor = colors.outline,
                                    selectedBorderColor = colors.primary
                                )
                            )
                        }
                    }
                }
            }

            // 6. Traffic Police WhatsApp & Report Preview
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = colors.surface),
                border = BorderStroke(1.dp, colors.outline)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = if (BuildConfig.INTERNAL_TESTING) {
                            "Traffic Police WhatsApp (disabled in testing)"
                        } else {
                            "Target Traffic Police WhatsApp"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = uiState.targetWhatsAppNumber,
                        onValueChange = viewModel::onTargetNumberChanged,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Helpline WhatsApp Number") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = if (BuildConfig.INTERNAL_TESTING) {
                            "Report preview only — sending disabled"
                        } else {
                            "Formatted WhatsApp Report Preview"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.surfaceVariant)
                            .padding(12.dp)
                    ) {
                        Text(
                            text = uiState.formattedReportPreview,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = colors.onSurface
                        )
                    }
                }
            }

            // 7. Grouped Bundle Primary CTA + Individual Quick Sends + Delete
            Button(
                onClick = { viewModel.dispatchGroupedBundleViaWhatsApp(context) },
                enabled = !BuildConfig.INTERNAL_TESTING && !uiState.isUpdatingComposite && !uiState.isRunningDeferredAnpr && uiState.groupedFiles.isNotEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary
                )
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (BuildConfig.INTERNAL_TESTING) {
                        "Sending disabled in internal testing"
                    } else {
                        "Send Grouped Evidence Bundle (${uiState.groupedFiles.size} items)"
                    },
                    style = MaterialTheme.typography.labelLarge
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { viewModel.dispatchImageViaWhatsApp(context) },
                    enabled = !BuildConfig.INTERNAL_TESTING && uiState.compositeImagePath.isNotBlank() && File(uiState.compositeImagePath).exists(),
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (BuildConfig.INTERNAL_TESTING) "Photo send disabled" else "Photo Only", fontSize = 12.sp)
                }

                OutlinedButton(
                    onClick = { viewModel.dispatchVideoViaWhatsApp(context) },
                    enabled = !BuildConfig.INTERNAL_TESTING && File(incident.videoClipPath).exists(),
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.VideoFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (BuildConfig.INTERNAL_TESTING) "Video send disabled" else "Video Only", fontSize = 12.sp)
                }
            }

            OutlinedButton(
                onClick = viewModel::dismissAndDeleteIncident,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, colors.error.copy(alpha = 0.5f))
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = null,
                    tint = colors.error
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Don't Report — Delete from Photos & Vault",
                    color = colors.error,
                    style = MaterialTheme.typography.labelLarge
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun EvidenceAssetTile(
    label: String,
    filePath: String,
    fallbackIcon: androidx.compose.ui.graphics.vector.ImageVector,
    accentColor: Color,
    isReady: Boolean = filePath.isNotBlank() && File(filePath).exists(),
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surfaceVariant)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(if (isReady) Color.Black else colors.surface),
            contentAlignment = Alignment.Center
        ) {
            if (filePath.isNotBlank() && File(filePath).exists()) {
                AsyncImage(
                    model = File(filePath),
                    contentDescription = label,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = fallbackIcon,
                    contentDescription = null,
                    tint = if (isReady) accentColor else colors.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(28.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (isReady) accentColor else colors.onSurfaceVariant,
            maxLines = 1
        )
    }
}
