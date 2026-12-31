package com.filo.filemanager.ui

import android.os.Environment
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.filo.filemanager.R
import com.filo.filemanager.ui.expressive.ExpressiveColors
import com.filo.filemanager.ui.expressive.ExpressiveTheme
import com.filo.filemanager.ui.theme.LocalAppFont
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class FolderSizeEntry(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val fileCount: Int
)

private enum class AnalyzerSort { SIZE, NAME, COUNT }

private data class DistributionSegment(
    val label: String,
    val bytes: Long,
    val color: Color,
    val path: String? = null,
    val isDirectory: Boolean = false
)

private data class ScanResult(
    val entries: List<FolderSizeEntry>,
    val error: Boolean = false
)

private val analyzerPalette = listOf(
    ExpressiveColors.OrionPurple,
    ExpressiveColors.OrionBlue,
    ExpressiveColors.OrionTeal,
    ExpressiveColors.OrionAmber,
    ExpressiveColors.OrionGreen
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FolderAnalyzerScreen(
    initialRoot: String = Environment.getExternalStorageDirectory().absolutePath,
    onClose: () -> Unit,
    onOpenFolder: ((String) -> Unit)? = null
) {
    val colors = ExpressiveTheme.colors
    val context = LocalContext.current
    var currentPath by remember { mutableStateOf(initialRoot) }
    var pathStack by remember { mutableStateOf(listOf(initialRoot)) }
    var entries by remember { mutableStateOf<List<FolderSizeEntry>>(emptyList()) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var sortMode by remember { mutableStateOf(AnalyzerSort.SIZE) }

    val navigateUp = {
        if (pathStack.size > 1) {
            val nextStack = pathStack.dropLast(1)
            pathStack = nextStack
            currentPath = nextStack.last()
        } else {
            onClose()
        }
    }

    val openDirectory: (String) -> Unit = { path ->
        pathStack = pathStack + path
        currentPath = path
    }

    BackHandler { navigateUp() }

    LaunchedEffect(currentPath, refreshTick) {
        loading = true
        errorMessage = null
        val result = withContext(Dispatchers.IO) {
            runCatching { analyzeDirectorySizes(File(currentPath)) }
                .getOrElse { ScanResult(emptyList(), error = true) }
        }
        entries = result.entries
        errorMessage = if (result.error) context.getString(R.string.analyzer_ext_error_unreadable) else null
        loading = false
    }

    val totalRawBytes = remember(entries) { entries.sumOf { it.sizeBytes } }
    val totalBytes = totalRawBytes.coerceAtLeast(1L)

    val sortedEntries = remember(entries, sortMode) {
        when (sortMode) {
            AnalyzerSort.SIZE -> entries.sortedByDescending { it.sizeBytes }
            AnalyzerSort.NAME -> entries.sortedBy { it.name.lowercase(Locale.getDefault()) }
            AnalyzerSort.COUNT -> entries.sortedWith(
                compareByDescending<FolderSizeEntry> { it.fileCount }.thenByDescending { it.sizeBytes }
            )
        }
    }

    val otherLabel = stringResource(R.string.analyzer_ext_other)
    val distributionSegments = remember(entries, otherLabel, colors.muted) {
        val bySize = entries.sortedByDescending { it.sizeBytes }
        val top = bySize.take(analyzerPalette.size)
        val segments = top.mapIndexed { idx, entry ->
            DistributionSegment(
                label = entry.name,
                bytes = entry.sizeBytes,
                color = analyzerPalette[idx],
                path = entry.path,
                isDirectory = entry.isDirectory
            )
        }.toMutableList()
        if (bySize.size > analyzerPalette.size) {
            val otherBytes = bySize.drop(analyzerPalette.size).sumOf { it.sizeBytes }
            if (otherBytes > 0L) {
                segments.add(
                    DistributionSegment(
                        label = otherLabel,
                        bytes = otherBytes,
                        color = colors.muted.copy(alpha = 0.55f)
                    )
                )
            }
        }
        segments
    }

    val colorByPath = remember(distributionSegments, colors.muted) {
        distributionSegments
            .filter { it.path != null }
            .associate { it.path!! to it.color }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = navigateUp) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back), tint = colors.text)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.analyzer_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = LocalAppFont.current,
                    color = colors.text
                )
                Text(
                    text = currentPath,
                    fontSize = 12.sp,
                    fontFamily = LocalAppFont.current,
                    color = colors.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = { refreshTick++ }) {
                Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.analyzer_rescan), tint = colors.text)
            }
        }

        when {
            loading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ExpressiveCircularLoader(size = 40.dp, color = colors.accent)
                        Text(
                            text = stringResource(R.string.analyzer_calculating),
                            fontSize = 13.sp,
                            fontFamily = LocalAppFont.current,
                            color = colors.muted
                        )
                    }
                }
            }

            errorMessage != null -> {
                Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FolderOff,
                            contentDescription = null,
                            tint = ExpressiveColors.OrionRose,
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = stringResource(R.string.analyzer_ext_error_title),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = LocalAppFont.current,
                            color = colors.text
                        )
                        Text(
                            text = errorMessage ?: "",
                            fontSize = 13.sp,
                            fontFamily = LocalAppFont.current,
                            color = colors.muted
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Button(onClick = { refreshTick++ }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.analyzer_ext_retry), fontFamily = LocalAppFont.current)
                        }
                    }
                }
            }

            entries.isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FolderOpen,
                            contentDescription = null,
                            tint = colors.muted,
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = stringResource(R.string.analyzer_ext_empty_title),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = LocalAppFont.current,
                            color = colors.text
                        )
                        Text(
                            text = stringResource(R.string.analyzer_ext_empty_subtitle),
                            fontSize = 13.sp,
                            fontFamily = LocalAppFont.current,
                            color = colors.muted
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        OutlinedButton(onClick = { refreshTick++ }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.analyzer_ext_retry), fontFamily = LocalAppFont.current)
                        }
                    }
                }
            }

            else -> {
                // Top Space Distribution stacked proportional bar + compact legend
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(colors.container)
                        .border(1.dp, colors.line.copy(alpha = colors.lineAlpha), RoundedCornerShape(20.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = stringResource(R.string.analyzer_ext_distribution_title),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = LocalAppFont.current,
                                color = colors.text
                            )
                            Text(
                                text = stringResource(R.string.analyzer_ext_items_count_fmt, entries.size),
                                fontSize = 12.sp,
                                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                fontFamily = LocalAppFont.current,
                                color = colors.muted
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = formatBytesReadable(totalRawBytes),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                fontFamily = LocalAppFont.current,
                                color = colors.text
                            )
                            Text(
                                text = stringResource(R.string.analyzer_total_in_folder),
                                fontSize = 12.sp,
                                fontFamily = LocalAppFont.current,
                                color = colors.muted
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(22.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.card),
                        horizontalArrangement = Arrangement.spacedBy(1.5.dp)
                    ) {
                        distributionSegments.forEach { seg ->
                            val frac = (seg.bytes.toFloat() / totalBytes.toFloat()).coerceAtLeast(0.025f)
                            Box(
                                modifier = Modifier
                                    .weight(frac)
                                    .fillMaxHeight()
                                    .background(seg.color)
                                    .then(
                                        if (seg.isDirectory && seg.path != null) {
                                            Modifier.clickable { openDirectory(seg.path) }
                                        } else {
                                            Modifier
                                        }
                                    )
                            )
                        }
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        distributionSegments.forEach { seg ->
                            val pct = (seg.bytes.toFloat() / totalBytes.toFloat()) * 100f
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = if (seg.isDirectory && seg.path != null) {
                                    Modifier.clickable { openDirectory(seg.path) }
                                } else {
                                    Modifier
                                }
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(seg.color)
                                )
                                Text(
                                    text = seg.label,
                                    fontSize = 12.sp,
                                    fontFamily = LocalAppFont.current,
                                    color = colors.text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 110.dp)
                                )
                                Text(
                                    text = String.format(Locale.US, "%.1f%%", pct),
                                    fontSize = 11.sp,
                                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                    fontFamily = LocalAppFont.current,
                                    color = colors.muted
                                )
                            }
                        }
                    }
                }

                // Sort chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val chips = listOf(
                        AnalyzerSort.SIZE to R.string.analyzer_ext_sort_size,
                        AnalyzerSort.NAME to R.string.analyzer_ext_sort_name,
                        AnalyzerSort.COUNT to R.string.analyzer_ext_sort_count
                    )
                    chips.forEach { (mode, labelRes) ->
                        FilterChip(
                            selected = sortMode == mode,
                            onClick = { sortMode = mode },
                            label = {
                                Text(
                                    text = stringResource(labelRes),
                                    fontSize = 12.sp,
                                    fontFamily = LocalAppFont.current
                                )
                            }
                        )
                    }
                }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(sortedEntries, key = { _, e -> e.path }) { idx, entry ->
                        val ratio = (entry.sizeBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                        val animatedRatio by animateFloatAsState(
                            targetValue = ratio,
                            animationSpec = tween(durationMillis = 450, easing = FastOutSlowInEasing),
                            label = "analyzer_bar_ratio"
                        )
                        val accent = colorByPath[entry.path]
                            ?: if (idx < analyzerPalette.size && sortMode == AnalyzerSort.SIZE) {
                                analyzerPalette[idx]
                            } else {
                                colors.muted.copy(alpha = 0.7f)
                            }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .animateItem()
                                .clip(RoundedCornerShape(16.dp))
                                .background(colors.container)
                                .border(1.dp, colors.line.copy(alpha = colors.lineAlpha), RoundedCornerShape(16.dp))
                                .clickable {
                                    if (entry.isDirectory) {
                                        openDirectory(entry.path)
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = if (entry.isDirectory) Icons.Outlined.Folder else Icons.Outlined.InsertDriveFile,
                                    contentDescription = null,
                                    tint = accent,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.name,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        fontFamily = LocalAppFont.current,
                                        color = colors.text,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (entry.isDirectory) {
                                        Text(
                                            text = stringResource(R.string.analyzer_files_count_fmt, entry.fileCount),
                                            fontSize = 12.sp,
                                            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                            fontFamily = LocalAppFont.current,
                                            color = colors.muted
                                        )
                                    }
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        text = formatBytesReadable(entry.sizeBytes),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                        fontFamily = LocalAppFont.current,
                                        color = colors.text
                                    )
                                    Text(
                                        text = String.format(Locale.US, "%.1f%%", ratio * 100f),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                        fontFamily = LocalAppFont.current,
                                        color = accent
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(colors.card)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(if (ratio > 0f) animatedRatio.coerceIn(0.01f, 1f) else 0f)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(50))
                                        .background(accent)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private suspend fun analyzeDirectorySizes(root: File): ScanResult = withContext(Dispatchers.IO) {
    if (!root.exists() || !root.isDirectory) return@withContext ScanResult(emptyList(), error = true)
    val children = try {
        root.listFiles()
    } catch (_: Exception) {
        return@withContext ScanResult(emptyList(), error = true)
    } ?: return@withContext ScanResult(emptyList(), error = true)
    val out = ArrayList<FolderSizeEntry>(children.size)
    for (child in children) {
        if (!isActive) break
        if (child.isDirectory) {
            var bytes = 0L
            var count = 0
            val stack = ArrayDeque<File>()
            stack.addLast(child)
            while (stack.isNotEmpty() && isActive) {
                val d = stack.removeLast()
                val sub = try { d.listFiles() } catch (_: Exception) { null } ?: continue
                for (f in sub) {
                    if (f.isFile) {
                        bytes += f.length()
                        count++
                    } else if (f.isDirectory) {
                        stack.addLast(f)
                    }
                }
            }
            out.add(FolderSizeEntry(child.absolutePath, child.name, true, bytes, count))
        } else if (child.isFile) {
            out.add(FolderSizeEntry(child.absolutePath, child.name, false, child.length(), 1))
        }
    }
    ScanResult(out.sortedByDescending { it.sizeBytes }, error = false)
}

private fun formatBytesReadable(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = bytes.toDouble()
    var i = 0
    while (v >= 1024.0 && i < units.lastIndex) {
        v /= 1024.0
        i++
    }
    return String.format(Locale.US, "%.1f %s", v, units[i])
}
