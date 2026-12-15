package com.roadwatch.app.ui.history

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.roadwatch.app.BuildConfig
import com.roadwatch.app.domain.model.Incident
import com.roadwatch.app.domain.model.IncidentStatus
import com.roadwatch.app.domain.model.ProcessingProgress
import com.roadwatch.app.domain.report.ReportFormatter
import com.roadwatch.app.domain.telemetry.TelemetrySidecarStore
import com.roadwatch.app.media.RawDriveChunk
import com.roadwatch.app.ui.components.RoadWatchVideoPlayer
import com.roadwatch.app.ui.components.formatMediaTime
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    viewModel: HistoryViewModel,
    initialTab: Int = 0,
    onBack: () -> Unit,
    onOpenIncident: (Long) -> Unit,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val incidents by viewModel.incidents.collectAsStateWithLifecycle()
    val ringState by viewModel.ringState.collectAsStateWithLifecycle()
    val serviceState by viewModel.serviceState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val colors = MaterialTheme.colorScheme

    var selectedTab by rememberSaveable { mutableIntStateOf(initialTab.coerceIn(0, 1)) }
    var inspectingChunk by remember { mutableStateOf<RawDriveChunk?>(null) }

    LaunchedEffect(Unit) {
        viewModel.refreshRingStats()
    }

    LaunchedEffect(serviceState.rawSegmentCount) {
        viewModel.refreshRingStats()
    }

    LaunchedEffect(Unit) {
        viewModel.openIncidentEvents.collect { incidentId ->
            inspectingChunk = null
            onOpenIncident(incidentId)
        }
    }

    LaunchedEffect(ringState.scanMessage) {
        ringState.scanMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessage()
        }
    }

    Scaffold(
        containerColor = colors.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Drive Vault & Footage", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = if (selectedTab == 0) {
                                "Flagged videos & evidence saved to DCIM/RoadWatch"
                            } else {
                                "${ringState.rawChunks.size} raw clip(s) • ${ringState.ringUsedMb} MB used"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refreshRingStats() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh footage")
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
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = colors.surface,
                contentColor = colors.primary
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = {
                        Text(
                            text = "Flagged Clips (${incidents.size})",
                            fontWeight = if (selectedTab == 0) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = {
                        selectedTab = 1
                        viewModel.refreshRingStats()
                    },
                    text = {
                        Text(
                            text = "Full Drive Footage (${ringState.rawChunks.size})",
                            fontWeight = if (selectedTab == 1) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }

            if (selectedTab == 0) {
                FlaggedIncidentsTabContent(
                    incidents = incidents,
                    ringState = ringState,
                    onScanRecentDrive = { viewModel.triggerDriveRingScanNow(context) },
                    onOpenRawTab = {
                        selectedTab = 1
                        viewModel.refreshRingStats()
                    },
                    onOpenIncident = onOpenIncident,
                    onQuickWhatsApp = { inc -> viewModel.quickReportViaWhatsApp(context, inc) },
                    onDeleteIncident = { id -> viewModel.deleteIncident(id) }
                )
            } else {
                RawDriveFootageTabContent(
                    chunks = ringState.rawChunks,
                    isLoading = ringState.isLoadingRawChunks,
                    activeChunkBytes = serviceState.activeChunkBytes,
                    activeElapsedSec = serviceState.bufferElapsedSec,
                    isRecordingNow = serviceState.isRecordingBuffer,
                    onInspectChunk = { chunk -> inspectingChunk = chunk },
                    onTogglePin = viewModel::togglePinRawChunk,
                    onExportToPhotos = viewModel::exportRawChunkToPhotos,
                    onDeleteChunk = viewModel::deleteRawChunk
                )
            }
        }
    }

    inspectingChunk?.let { chunk ->
        RawChunkInspectorDialog(
            chunk = chunk,
            isExtracting = ringState.isExtractingRawFlag,
            extractProgress = ringState.extractProgress,
            loadSamples = { cb -> viewModel.loadSidecarSamples(chunk.file, cb) },
            onFlagMoment = { offsetMs -> viewModel.flagMomentFromRawChunk(chunk, offsetMs) },
            onExportFullClip = { viewModel.exportRawChunkToPhotos(chunk) },
            onDismiss = {
                if (!ringState.isExtractingRawFlag) inspectingChunk = null
            }
        )
    }
}

@Composable
private fun FlaggedIncidentsTabContent(
    incidents: List<Incident>,
    ringState: HistoryRingState,
    onScanRecentDrive: () -> Unit,
    onOpenRawTab: () -> Unit,
    onOpenIncident: (Long) -> Unit,
    onQuickWhatsApp: (Incident) -> Unit,
    onDeleteIncident: (Long) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxSize()) {
        if (ringState.unscannedChunks > 0) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = colors.secondaryContainer),
                border = BorderStroke(1.dp, colors.secondary.copy(alpha = 0.55f))
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "Recent Drive Ready to Review (${ringState.unscannedChunks} raw segment(s))",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.secondary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Auto-scans after each drive, or watch & flag personally in Full Drive Footage.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onScanRecentDrive,
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("AI Scan Now", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = onOpenRawTab,
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.Videocam, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Watch Raw", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        if (incidents.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Default.DirectionsCar,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(54.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "No Flagged Incidents Yet",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Flagged clips, crashes, and detected violations appear here & in Google Photos (DCIM/RoadWatch). You can also review raw recordings in the Full Drive Footage tab.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant
                    )
                    if (ringState.rawChunks.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Button(onClick = onOpenRawTab, shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Default.Videocam, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Open Full Drive Footage (${ringState.rawChunks.size})")
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(incidents, key = { it.id }) { incident ->
                    IncidentHistoryCard(
                        incident = incident,
                        isPreparingReport = ringState.busyIncidentId == incident.id,
                        onClick = { onOpenIncident(incident.id) },
                        onQuickWhatsApp = { onQuickWhatsApp(incident) },
                        onDelete = { onDeleteIncident(incident.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun RawDriveFootageTabContent(
    chunks: List<RawDriveChunk>,
    isLoading: Boolean,
    activeChunkBytes: Long,
    activeElapsedSec: Int,
    isRecordingNow: Boolean,
    onInspectChunk: (RawDriveChunk) -> Unit,
    onTogglePin: (RawDriveChunk) -> Unit,
    onExportToPhotos: (RawDriveChunk) -> Unit,
    onDeleteChunk: (RawDriveChunk) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    if (isLoading && chunks.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = colors.primary)
        }
        return
    }

    if (chunks.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Default.Videocam,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(54.dp)
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "No Raw Drive Recordings Yet",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Tap Start on the dashcam screen or connect Android Auto to begin recording. Every segment will appear here so you can watch & flag any moment personally.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant
                )
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(chunks, key = { it.file.absolutePath }) { chunk ->
            RawDriveChunkCard(
                chunk = chunk,
                liveBytes = if (chunk.isActivelyRecording && isRecordingNow) activeChunkBytes else chunk.sizeBytes,
                liveElapsedSec = if (chunk.isActivelyRecording && isRecordingNow) activeElapsedSec else (chunk.durationMs / 1000L).toInt(),
                onWatchAndFlag = { onInspectChunk(chunk) },
                onTogglePin = { onTogglePin(chunk) },
                onExportToPhotos = { onExportToPhotos(chunk) },
                onDelete = { onDeleteChunk(chunk) }
            )
        }
    }
}

@Composable
private fun RawDriveChunkCard(
    chunk: RawDriveChunk,
    liveBytes: Long,
    liveElapsedSec: Int,
    onWatchAndFlag: () -> Unit,
    onTogglePin: () -> Unit,
    onExportToPhotos: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val sizeMb = liveBytes / (1024f * 1024f)
    val durText = formatMediaTime(liveElapsedSec * 1000L)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !chunk.isActivelyRecording, onClick = onWatchAndFlag),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        border = BorderStroke(
            width = if (chunk.isActivelyRecording || chunk.isPinned) 1.5.dp else 1.dp,
            color = when {
                chunk.isActivelyRecording -> colors.error
                chunk.isPinned -> colors.primary
                else -> colors.outline
            }
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 104.dp, height = 68.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    val thumb = File(chunk.thumbnailPath)
                    if (!chunk.isActivelyRecording && chunk.thumbnailPath.isNotBlank() && thumb.exists()) {
                        AsyncImage(
                            model = thumb,
                            contentDescription = "Raw drive thumbnail",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Icon(
                        imageVector = if (chunk.isActivelyRecording) Icons.Default.FiberManualRecord else Icons.Default.PlayCircleOutline,
                        contentDescription = null,
                        tint = if (chunk.isActivelyRecording) colors.error else Color.White.copy(alpha = 0.9f),
                        modifier = Modifier.size(if (chunk.isActivelyRecording) 22.dp else 34.dp)
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (chunk.isActivelyRecording) "RECORDING LIVE" else durText,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = if (chunk.isActivelyRecording) colors.error else colors.primary
                        )
                        Text(
                            text = String.format(Locale.US, "• %.1f MB", sizeMb),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = colors.onSurface
                        )
                        if (chunk.isPinned) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = "Pinned",
                                tint = colors.primary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }

                    Text(
                        text = ReportFormatter.formatTimestampIst(chunk.startTimeMs),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    val speedNote = if (chunk.peakSpeedKmh >= 1f) {
                        if (BuildConfig.INTERNAL_TESTING) "Speed unverified" else "Peak ${chunk.peakSpeedKmh.roundToInt()} km/h"
                    } else {
                        "Stationary / Slow"
                    }
                    val gpsNote = if (chunk.hasGps) "GPS Synced" else "No GPS lock"
                    val scanNote = if (chunk.isActivelyRecording) "Writing to disk..." else if (chunk.isScanned) "AI Scanned" else "Unscanned"
                    Text(
                        text = "$speedNote • $gpsNote • $scanNote",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (!chunk.isActivelyRecording) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = onWatchAndFlag,
                        modifier = Modifier.weight(1f).height(38.dp),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                    ) {
                        Icon(Icons.Default.Flag, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Watch & Flag Moment", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    IconButton(onClick = onTogglePin, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = if (chunk.isPinned) Icons.Default.Lock else Icons.Default.LockOpen,
                            contentDescription = if (chunk.isPinned) "Unpin" else "Pin",
                            tint = if (chunk.isPinned) colors.primary else colors.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onExportToPhotos, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = "Save to Photos",
                            tint = colors.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Delete raw clip",
                            tint = colors.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RawChunkInspectorDialog(
    chunk: RawDriveChunk,
    isExtracting: Boolean,
    extractProgress: ProcessingProgress?,
    loadSamples: ((List<TelemetrySidecarStore.TelemetrySample>) -> Unit) -> Unit,
    onFlagMoment: (Long) -> Unit,
    onExportFullClip: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var currentPosMs by remember(chunk.file.absolutePath) { mutableLongStateOf(0L) }
    var sidecarSamples by remember(chunk.file.absolutePath) {
        mutableStateOf<List<TelemetrySidecarStore.TelemetrySample>>(emptyList())
    }

    LaunchedEffect(chunk.file.absolutePath) {
        loadSamples { sidecarSamples = it }
    }

    val syncedTelemetry = remember(sidecarSamples, currentPosMs) {
        TelemetrySidecarStore.lookupAtOffset(sidecarSamples, currentPosMs, strict = BuildConfig.INTERNAL_TESTING)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .padding(vertical = 16.dp),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = colors.surface),
            border = BorderStroke(1.dp, colors.outline)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Review Drive Recording",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = colors.onSurface
                        )
                        Text(
                            text = ReportFormatter.formatTimestampIst(chunk.startTimeMs),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss, enabled = !isExtracting) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                RoadWatchVideoPlayer(
                    videoFile = chunk.file,
                    autoPlay = true,
                    onPositionChanged = { pos -> currentPosMs = pos }
                )

                // Live synchronized telemetry readout at scrubber position
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceVariant)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    val speedStr = syncedTelemetry?.takeIf { !BuildConfig.INTERNAL_TESTING || it.hasSpeed }
                        ?.let { "${it.speedKmh.roundToInt()} km/h" } ?: "-- km/h"
                    val gpsStr = if (syncedTelemetry != null && (syncedTelemetry.latitude != 0.0 || syncedTelemetry.longitude != 0.0)) {
                        String.format(Locale.US, "%.4f, %.4f", syncedTelemetry.latitude, syncedTelemetry.longitude)
                    } else {
                        "No GPS in segment"
                    }
                    Text(
                        text = "At ${formatMediaTime(currentPosMs)} • $speedStr • GPS: $gpsStr",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = colors.onSurface
                    )
                }

                if (isExtracting) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = extractProgress?.stageMessage ?: "Extracting & analyzing flagged moment...",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.primary
                        )
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                        )
                    }
                } else {
                    Button(
                        onClick = { onFlagMoment(currentPosMs) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.error,
                            contentColor = Color.White
                        )
                    ) {
                        Icon(Icons.Default.Flag, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Flag & Extract Moment at ${formatMediaTime(currentPosMs)} (±15s)",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }

                    OutlinedButton(
                        onClick = onExportFullClip,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Save Full Segment to Google Photos", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun IncidentHistoryCard(
    incident: Incident,
    isPreparingReport: Boolean,
    onClick: () -> Unit,
    onQuickWhatsApp: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val badgeColor = when {
        incident.isPriorityAccident -> colors.error
        incident.status == IncidentStatus.DISPATCHED -> colors.primary
        incident.status == IncidentStatus.PENDING_ANALYSIS -> colors.secondary
        else -> colors.tertiary
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        border = BorderStroke(
            width = if (incident.isPriorityAccident) 1.5.dp else 1.dp,
            color = if (incident.isPriorityAccident) colors.error.copy(alpha = 0.7f) else colors.outline
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 96.dp, height = 74.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    val imgFile = File(incident.compositeImagePath)
                    if (incident.compositeImagePath.isNotBlank() && imgFile.exists()) {
                        AsyncImage(
                            model = imgFile,
                            contentDescription = "Evidence thumbnail",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.DirectionsCar,
                            contentDescription = null,
                            tint = colors.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = when {
                                incident.isPriorityAccident && incident.plateNumber.isBlank() -> "ACCIDENT CLIP"
                                incident.status == IncidentStatus.PENDING_ANALYSIS -> "READY TO ANALYZE"
                                incident.plateNumber.isBlank() -> "UNREADABLE"
                                else -> incident.plateNumber
                            },
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = if (incident.isPriorityAccident) colors.error else if (incident.status == IncidentStatus.PENDING_ANALYSIS) colors.secondary else colors.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (incident.isProtected) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(colors.error.copy(alpha = 0.16f))
                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = colors.error,
                                    modifier = Modifier.size(10.dp)
                                )
                                Text(
                                    text = "PROTECTED",
                                    color = colors.error,
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(badgeColor.copy(alpha = 0.16f))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = incident.status.label.uppercase(),
                                    color = badgeColor,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    val faceTag = if (incident.faceCropPath.isNotBlank()) " • Face" else ""
                    Text(
                        text = "${incident.triggerSource.label} • ${incident.violationType.displayName}$faceTag",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = ReportFormatter.formatTimestampIst(incident.timestampMillis),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1
                    )
                    Text(
                        text = if (incident.isProtected) {
                            "Kept safely • ${incident.address}"
                        } else if (incident.mediaStoreVideoUri.isNotBlank()) {
                            "In Photos (DCIM/RoadWatch) • ${incident.address}"
                        } else {
                            incident.address
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = "Delete incident",
                        tint = colors.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Button(
                onClick = onQuickWhatsApp,
                enabled = !BuildConfig.INTERNAL_TESTING && !isPreparingReport,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(38.dp),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer
                )
            ) {
                if (isPreparingReport) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = colors.onPrimaryContainer
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Preparing Evidence for WhatsApp...", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                } else {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (incident.status == IncidentStatus.PENDING_ANALYSIS) {
                            "1-Tap Analyze & Report on WhatsApp"
                        } else {
                            "1-Tap Report on WhatsApp"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}
