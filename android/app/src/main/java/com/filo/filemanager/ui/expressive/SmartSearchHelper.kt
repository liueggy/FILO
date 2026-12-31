package com.filo.filemanager.ui.expressive

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.filo.filemanager.FileItem
import com.filo.filemanager.R
import com.filo.filemanager.search.FileSearchEngine
import com.filo.filemanager.search.SavedSearchPreset
import com.filo.filemanager.search.SearchResultStats
import com.filo.filemanager.ui.theme.LocalAppFont
import java.util.Locale

data class SmartSearchFilter(
    val minSizeBytes: Long? = null,
    val maxAgeDays: Int? = null,
    val extensionGroup: String? = null, // null, "pdf", "image", "video", "audio", "doc", "apk", "archive"
    val searchInsideText: Boolean = false,
    val includePdf: Boolean = false
) {
    val isActive: Boolean
        get() = minSizeBytes != null || maxAgeDays != null || extensionGroup != null || searchInsideText
}

object SmartSearchHelper {

    private val docExts = setOf("pdf", "doc", "docx", "txt", "rtf", "odt", "xls", "xlsx", "ods", "ppt", "pptx", "odp", "csv", "md", "epub")
    private val imgExts = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg")
    private val vidExts = setOf("mp4", "mkv", "avi", "mov", "webm", "3gp", "m4v", "wmv", "flv")
    private val audioExts = setOf("mp3", "wav", "flac", "ogg", "m4a", "aac", "opus", "wma")
    private val apkExts = setOf("apk", "apks", "xapk", "apkm", "aab")
    private val archiveExts = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz")

    fun filterItems(items: List<FileItem>, filter: SmartSearchFilter, nowMs: Long = System.currentTimeMillis()): List<FileItem> {
        if (!filter.isActive) return items
        return items.filter { item ->
            if (item.type == "folder" && (filter.minSizeBytes != null || filter.extensionGroup != null)) {
                return@filter false
            }
            if (filter.minSizeBytes != null && item.sizeBytes < filter.minSizeBytes) {
                return@filter false
            }
            if (filter.maxAgeDays != null) {
                val cutoff = nowMs - filter.maxAgeDays.toLong() * 86_400_000L
                if (item.lastModified < cutoff) return@filter false
            }
            if (filter.extensionGroup != null) {
                val ext = item.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val match = when (filter.extensionGroup) {
                    "pdf" -> ext == "pdf"
                    "image" -> ext in imgExts
                    "video" -> ext in vidExts
                    "audio" -> ext in audioExts
                    "doc" -> ext in docExts
                    "apk" -> ext in apkExts
                    "archive" -> ext in archiveExts
                    else -> ext == filter.extensionGroup
                }
                if (!match) return@filter false
            }
            true
        }
    }

    suspend fun searchInsideTextFiles(
        folderPath: String,
        query: String,
        maxFiles: Int = 200,
        maxFileBytes: Long = 2L * 1024L * 1024L
    ): Set<String> = FileSearchEngine.searchContent(
        folderPath = folderPath,
        query = query,
        maxFiles = maxFiles,
        maxFileBytes = maxFileBytes,
        includePdf = false
    ).matchedPaths

    fun loadSavedFilter(context: Context): SmartSearchFilter {
        val p = context.getSharedPreferences("filo_smart_search", Context.MODE_PRIVATE)
        val minSize = p.getLong("min_size", -1L).takeIf { it > 0L }
        val maxAge = p.getInt("max_age", -1).takeIf { it > 0 }
        val ext = p.getString("ext", null)?.takeIf { it.isNotBlank() }
        val includePdf = p.getBoolean("include_pdf", false)
        return SmartSearchFilter(
            minSizeBytes = minSize,
            maxAgeDays = maxAge,
            extensionGroup = ext,
            includePdf = includePdf
        )
    }

    fun saveFilter(context: Context, filter: SmartSearchFilter) {
        context.getSharedPreferences("filo_smart_search", Context.MODE_PRIVATE).edit()
            .putLong("min_size", filter.minSizeBytes ?: -1L)
            .putInt("max_age", filter.maxAgeDays ?: -1)
            .putString("ext", filter.extensionGroup.orEmpty())
            .putBoolean("include_pdf", filter.includePdf)
            .apply()
    }
}

@Composable
fun SmartSearchFilterRow(
    visible: Boolean,
    filter: SmartSearchFilter,
    contentSearchBusy: Boolean = false,
    onFilterChange: (SmartSearchFilter) -> Unit,
    onSavePreset: (() -> Unit)? = null
) {
    AnimatedVisibility(visible = visible) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SmartChip(
                label = stringResource(R.string.search_today),
                selected = filter.maxAgeDays == 1,
                onClick = { onFilterChange(filter.copy(maxAgeDays = if (filter.maxAgeDays == 1) null else 1)) }
            )
            SmartChip(
                label = stringResource(R.string.search_7_days),
                selected = filter.maxAgeDays == 7,
                onClick = { onFilterChange(filter.copy(maxAgeDays = if (filter.maxAgeDays == 7) null else 7)) }
            )
            SmartChip(
                label = "> 10 MB",
                selected = filter.minSizeBytes == 10L * 1024L * 1024L,
                tabularNums = true,
                onClick = {
                    val v = 10L * 1024L * 1024L
                    onFilterChange(filter.copy(minSizeBytes = if (filter.minSizeBytes == v) null else v))
                }
            )
            SmartChip(
                label = "> 50 MB",
                selected = filter.minSizeBytes == 50L * 1024L * 1024L,
                tabularNums = true,
                onClick = {
                    val v = 50L * 1024L * 1024L
                    onFilterChange(filter.copy(minSizeBytes = if (filter.minSizeBytes == v) null else v))
                }
            )
            listOf(
                "pdf" to "PDF",
                "doc" to stringResource(R.string.search_ext_docs),
                "image" to stringResource(R.string.search_ext_images),
                "video" to stringResource(R.string.search_ext_videos),
                "audio" to stringResource(R.string.search_ext_audio),
                "apk" to stringResource(R.string.search_ext_apks),
                "archive" to stringResource(R.string.search_ext_archives)
            ).forEach { (key, label) ->
                SmartChip(
                    label = label,
                    selected = filter.extensionGroup == key,
                    onClick = { onFilterChange(filter.copy(extensionGroup = if (filter.extensionGroup == key) null else key)) }
                )
            }
            SmartChip(
                label = stringResource(
                    if (contentSearchBusy) R.string.search_ext_scanning_text
                    else R.string.search_ext_in_text
                ),
                selected = filter.searchInsideText,
                onClick = {
                    val next = !filter.searchInsideText
                    onFilterChange(filter.copy(searchInsideText = next))
                }
            )
            if (filter.searchInsideText) {
                SmartChip(
                    label = stringResource(R.string.search_ext_include_pdf),
                    selected = filter.includePdf,
                    accent = ExpressiveColors.OrionPurple,
                    onClick = { onFilterChange(filter.copy(includePdf = !filter.includePdf)) }
                )
            }
            if (filter.isActive && onSavePreset != null) {
                SmartChip(
                    label = stringResource(R.string.search_ext_save_preset),
                    selected = false,
                    accent = ExpressiveColors.OrionTeal,
                    onClick = onSavePreset
                )
            }
            if (filter.isActive) {
                SmartChip(
                    label = stringResource(R.string.clear),
                    selected = false,
                    accent = ExpressiveColors.OrionRose,
                    onClick = { onFilterChange(SmartSearchFilter()) }
                )
            }
        }
    }
}

@Composable
fun SearchHistoryAndPresetsPanel(
    history: List<String>,
    presets: List<SavedSearchPreset>,
    onSelectQuery: (String) -> Unit,
    onRemoveQuery: (String) -> Unit,
    onClearHistory: () -> Unit,
    onSelectPreset: (SavedSearchPreset) -> Unit,
    onDeletePreset: (String) -> Unit
) {
    if (history.isEmpty() && presets.isEmpty()) return
    val colors = ExpressiveTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.container)
            .border(1.dp, colors.line.copy(alpha = colors.lineAlpha), RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (presets.isNotEmpty()) {
            Text(
                text = stringResource(R.string.search_ext_saved_presets),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = LocalAppFont.current,
                color = colors.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                presets.forEach { preset ->
                    RemovableSearchChip(
                        label = preset.name,
                        accent = ExpressiveColors.OrionTeal,
                        onClick = { onSelectPreset(preset) },
                        onRemove = { onDeletePreset(preset.id) }
                    )
                }
            }
        }
        if (history.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.search_ext_recent),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = LocalAppFont.current,
                    color = colors.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.search_ext_clear_all),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = LocalAppFont.current,
                    color = ExpressiveColors.OrionRose,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onClearHistory)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                history.forEach { q ->
                    RemovableSearchChip(
                        label = q,
                        accent = colors.accent,
                        onClick = { onSelectQuery(q) },
                        onRemove = { onRemoveQuery(q) }
                    )
                }
            }
        }
    }
}

@Composable
fun SearchStatusBanner(
    busy: Boolean,
    stats: SearchResultStats,
    onDismiss: (() -> Unit)? = null
) {
    val hasContent = busy || stats.invalidRegex || stats.skippedRemote || stats.truncated || stats.elapsedMs > 0L || stats.matchCount > 0
    val colors = ExpressiveTheme.colors
    AnimatedVisibility(
        visible = hasContent,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically()
    ) {
        val isWarning = stats.invalidRegex || stats.skippedRemote || stats.truncated
        val accent = when {
            busy -> colors.accent
            stats.invalidRegex || stats.skippedRemote -> ExpressiveColors.OrionRose
            stats.truncated -> ExpressiveColors.OrionAmber
            else -> ExpressiveColors.OrionGreen
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(accent.copy(alpha = 0.12f))
                .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = accent
                )
            } else {
                Icon(
                    imageVector = if (isWarning) Icons.Outlined.WarningAmber else Icons.Outlined.CheckCircle,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(15.dp)
                )
            }
            val message = when {
                busy -> stringResource(R.string.search_ext_scanning_text)
                stats.invalidRegex -> stringResource(R.string.search_ext_invalid_regex)
                stats.skippedRemote -> stringResource(R.string.search_ext_remote_unsupported)
                stats.truncated -> stringResource(R.string.search_ext_truncated_fmt, stats.totalScanned)
                else -> stringResource(R.string.search_ext_stats_fmt, stats.matchCount, stats.elapsedMs)
            }
            Text(
                text = message,
                fontSize = 12.sp,
                lineHeight = 16.5.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = LocalAppFont.current,
                color = colors.text,
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (!busy && onDismiss != null) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.clear),
                    tint = colors.muted,
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss)
                )
            }
        }
    }
}

/**
 * Highlights all plain-text (case-insensitive) or `regex:` matches inside [text].
 * Invalid regex queries gracefully return the unstyled [text].
 */
fun buildHighlightedSearchText(
    text: String,
    query: String,
    highlightColor: Color
): AnnotatedString {
    val needle = query.trim()
    if (needle.isEmpty() || text.isEmpty()) return AnnotatedString(text)
    val (regex, invalid) = FileSearchEngine.parseRegex(needle)
    if (invalid) return AnnotatedString(text)

    val span = SpanStyle(
        background = highlightColor.copy(alpha = 0.28f),
        fontWeight = FontWeight.SemiBold
    )

    return buildAnnotatedString {
        append(text)
        if (regex != null) {
            regex.findAll(text).forEach { m ->
                if (m.range.first <= m.range.last && m.range.last < text.length) {
                    addStyle(span, m.range.first, m.range.last + 1)
                }
            }
        } else {
            var startIndex = 0
            while (startIndex < text.length) {
                val found = text.indexOf(needle, startIndex = startIndex, ignoreCase = true)
                if (found < 0) break
                val end = (found + needle.length).coerceAtMost(text.length)
                if (end > found) {
                    addStyle(span, found, end)
                }
                startIndex = end.coerceAtLeast(found + 1)
            }
        }
    }
}

@Composable
private fun RemovableSearchChip(
    label: String,
    accent: Color,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    val colors = ExpressiveTheme.colors
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(accent.copy(alpha = 0.12f))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = LocalAppFont.current,
            color = colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 140.dp)
        )
        Icon(
            imageVector = Icons.Outlined.Close,
            contentDescription = stringResource(R.string.remove),
            tint = colors.muted,
            modifier = Modifier
                .size(14.dp)
                .clip(CircleShape)
                .clickable(onClick = onRemove)
        )
    }
}

@Composable
private fun SmartChip(
    label: String,
    selected: Boolean,
    accent: Color = ExpressiveTheme.colors.accent,
    tabularNums: Boolean = false,
    onClick: () -> Unit
) {
    val colors = ExpressiveTheme.colors
    val bg = if (selected) accent.copy(alpha = 0.16f) else colors.container
    val border = if (selected) accent.copy(alpha = 0.55f) else colors.line.copy(alpha = colors.lineAlpha)
    val fg = if (selected) accent else colors.text
    Text(
        text = label,
        fontSize = 12.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        fontFamily = LocalAppFont.current,
        color = fg,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = if (tabularNums) LocalTextStyle.current.copy(fontFeatureSettings = "tnum") else LocalTextStyle.current,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    )
}
