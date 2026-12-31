package com.filo.filemanager.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.filo.filemanager.R
import com.filo.filemanager.archive.EncryptedZipHelper
import com.filo.filemanager.server.WifiFileServer
import com.filo.filemanager.sync.*
import com.filo.filemanager.ui.expressive.ExpressiveColors
import com.filo.filemanager.ui.expressive.ExpressiveTheme
import com.filo.filemanager.ui.theme.LocalAppFont
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.DateFormat
import java.util.Date

private enum class PowerToolPage { MENU, WIFI, SYNC, ENCRYPTED_ZIP }

private const val SYNC_PREFS_NAME = "filo_folder_sync"
private const val KEY_SYNC_WIFI_ONLY = "sync_wifi_only"
private const val KEY_SYNC_REQUIRE_CHARGING = "sync_require_charging"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PowerToolsHubSheet(
    onDismiss: () -> Unit,
    onOpenAnalyzer: () -> Unit
) {
    val colors = ExpressiveTheme.colors
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val syncPrefs = remember(context) {
        context.getSharedPreferences(SYNC_PREFS_NAME, Context.MODE_PRIVATE)
    }

    var page by remember { mutableStateOf(PowerToolPage.MENU) }
    var serverRunning by remember { mutableStateOf(WifiFileServer.currentInstance() != null) }
    var serverPin by remember { mutableStateOf(WifiFileServer.currentInstance()?.pin.orEmpty()) }
    val localIp = remember(serverRunning) { WifiFileServer.getLocalIpAddress(context) }

    var syncRules by remember { mutableStateOf(FolderSyncEngine.loadRules(context)) }
    var syncHistory by remember { mutableStateOf(FolderSyncEngine.getHistory(context)) }
    var syncWifiOnly by remember { mutableStateOf(syncPrefs.getBoolean(KEY_SYNC_WIFI_ONLY, false)) }
    var syncRequireCharging by remember { mutableStateOf(syncPrefs.getBoolean(KEY_SYNC_REQUIRE_CHARGING, false)) }
    var newRuleName by remember { mutableStateOf(context.getString(R.string.power_ext_sync_default_rule_name)) }
    var newRuleSrc by remember {
        mutableStateOf(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS).absolutePath)
    }
    var newRuleDst by remember {
        mutableStateOf(File(Environment.getExternalStorageDirectory(), "FILO_Backups/Documents").absolutePath)
    }
    var newRuleMode by remember { mutableStateOf(SyncMode.ONE_WAY) }
    var newRuleSchedule by remember { mutableStateOf(SyncSchedule.DAILY) }
    var newRuleStrategy by remember { mutableStateOf(SyncConflictStrategy.KEEP_NEWEST) }
    var syncBusy by remember { mutableStateOf(false) }

    var zipName by remember { mutableStateOf("archive_${System.currentTimeMillis() % 10000}.zip") }
    var zipPassword by remember { mutableStateOf("") }
    var zipBusy by remember { mutableStateOf(false) }

    var bannerMessage by remember { mutableStateOf<String?>(null) }
    var bannerIsError by remember { mutableStateOf(false) }
    val showBanner: (String, Boolean) -> Unit = { msg, isErr ->
        bannerIsError = isErr
        bannerMessage = msg
    }

    val zipFilesPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            zipBusy = true
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    val tmpDir = File(context.cacheDir, "zip_stage_${System.currentTimeMillis()}").apply { mkdirs() }
                    try {
                        val usedNames = HashSet<String>()
                        val files = uris.mapIndexedNotNull { idx, uri ->
                            val rawName = resolveDisplayName(context, uri) ?: "item_${idx + 1}"
                            val safeName = sanitizeAndDeduplicateFileName(rawName, usedNames)
                            val f = File(tmpDir, safeName)
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                FileOutputStream(f).use { output -> input.copyTo(output) }
                            }
                            if (f.exists() && f.length() > 0) f else null
                        }
                        val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                        val outFile = File(dlDir, zipName.ifBlank { "filo_archive.zip" }.let { if (it.endsWith(".zip", true)) it else "$it.zip" })
                        EncryptedZipHelper.createZip(files, outFile, zipPassword.ifBlank { null })
                    } finally {
                        runCatching { tmpDir.deleteRecursively() }
                    }
                }
                zipBusy = false
                res.onSuccess {
                    showBanner(context.getString(R.string.power_ext_zip_created_fmt, it.name), false)
                }.onFailure {
                    showBanner(it.localizedMessage ?: context.getString(R.string.power_ext_zip_failed), true)
                }
            }
        }
    }

    val imagesToPdfPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                val res = PdfToolsHelper.imagesToPdf(context, uris, "filo_images")
                res.onSuccess {
                    showBanner(context.getString(R.string.power_ext_pdf_saved_fmt, it.name), false)
                }.onFailure {
                    showBanner(it.localizedMessage ?: context.getString(R.string.power_ext_pdf_failed), true)
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.container,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (page != PowerToolPage.MENU) {
                    IconButton(onClick = { page = PowerToolPage.MENU }) {
                        Icon(Icons.Outlined.ArrowBack, contentDescription = stringResource(R.string.back), tint = colors.text)
                    }
                }
                Text(
                    text = when (page) {
                        PowerToolPage.MENU -> stringResource(R.string.power_ext_title_menu)
                        PowerToolPage.WIFI -> stringResource(R.string.power_ext_title_wifi)
                        PowerToolPage.SYNC -> stringResource(R.string.power_ext_title_sync)
                        PowerToolPage.ENCRYPTED_ZIP -> stringResource(R.string.power_ext_title_zip)
                    },
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = LocalAppFont.current,
                    color = colors.text
                )
            }

            SheetStatusBanner(
                message = bannerMessage,
                isError = bannerIsError,
                onDismiss = { bannerMessage = null }
            )

            when (page) {
                PowerToolPage.MENU -> {
                    PowerToolTile(
                        Icons.Outlined.PieChart,
                        stringResource(R.string.power_ext_analyzer_title),
                        stringResource(R.string.power_ext_analyzer_subtitle),
                        ExpressiveColors.OrionPurple
                    ) {
                        onDismiss()
                        onOpenAnalyzer()
                    }
                    PowerToolTile(
                        Icons.Outlined.Wifi,
                        stringResource(R.string.power_ext_wifi_title),
                        if (serverRunning) {
                            stringResource(R.string.power_ext_wifi_running_fmt, localIp ?: "LAN")
                        } else {
                            stringResource(R.string.power_ext_wifi_idle_subtitle)
                        },
                        ExpressiveColors.OrionBlue
                    ) { page = PowerToolPage.WIFI }
                    PowerToolTile(
                        Icons.Outlined.Sync,
                        stringResource(R.string.power_ext_sync_title),
                        stringResource(R.string.power_ext_sync_rules_count_fmt, syncRules.size),
                        ExpressiveColors.OrionTeal
                    ) {
                        syncHistory = FolderSyncEngine.getHistory(context)
                        page = PowerToolPage.SYNC
                    }
                    PowerToolTile(
                        Icons.Outlined.Lock,
                        stringResource(R.string.power_ext_zip_title),
                        stringResource(R.string.power_ext_zip_subtitle),
                        ExpressiveColors.OrionAmber
                    ) { page = PowerToolPage.ENCRYPTED_ZIP }
                    PowerToolTile(
                        Icons.Outlined.PictureAsPdf,
                        stringResource(R.string.power_ext_pdf_title),
                        stringResource(R.string.power_ext_pdf_subtitle),
                        ExpressiveColors.OrionGreen
                    ) { imagesToPdfPicker.launch(arrayOf("image/*")) }
                }

                PowerToolPage.WIFI -> {
                    val url = "http://${localIp ?: "127.0.0.1"}:8080"
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(colors.card)
                            .border(1.dp, colors.line.copy(alpha = colors.lineAlpha), RoundedCornerShape(18.dp))
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(if (serverRunning) ExpressiveColors.OrionGreen else colors.muted)
                            )
                            Text(
                                text = stringResource(
                                    if (serverRunning) R.string.power_ext_wifi_status_active
                                    else R.string.power_ext_wifi_status_stopped
                                ),
                                fontWeight = FontWeight.SemiBold,
                                color = if (serverRunning) ExpressiveColors.OrionGreen else colors.muted
                            )
                        }
                        if (serverRunning) {
                            Text(
                                url,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 15.sp,
                                color = colors.text,
                                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                            )
                            Text(
                                stringResource(R.string.power_pin_fmt, serverPin),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.accent,
                                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(onClick = {
                                    clipboard.setText(AnnotatedString(url))
                                    showBanner(context.getString(R.string.power_ext_wifi_url_copied), false)
                                }) {
                                    Text(stringResource(R.string.power_copy_address), fontSize = 12.sp)
                                }
                                OutlinedButton(onClick = {
                                    clipboard.setText(AnnotatedString(serverPin))
                                    showBanner(context.getString(R.string.power_ext_wifi_pin_copied), false)
                                }) {
                                    Text(stringResource(R.string.power_ext_wifi_copy_pin), fontSize = 12.sp)
                                }
                                OutlinedButton(onClick = {
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(
                                            Intent.EXTRA_TEXT,
                                            context.getString(R.string.power_ext_wifi_share_text, url, serverPin)
                                        )
                                    }
                                    runCatching {
                                        context.startActivity(Intent.createChooser(shareIntent, null))
                                    }
                                }) {
                                    Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.power_ext_wifi_share_url), fontSize = 12.sp)
                                }
                            }
                        } else {
                            Text(
                                stringResource(R.string.power_wifi_hint),
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                                color = colors.muted
                            )
                        }
                    }
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (serverRunning) ExpressiveColors.OrionRose else colors.accent
                        ),
                        onClick = {
                            if (serverRunning) {
                                WifiFileServer.stopServer()
                                serverRunning = false
                                serverPin = ""
                            } else {
                                runCatching {
                                    val srv = WifiFileServer.startServer(8080)
                                    serverRunning = true
                                    serverPin = srv.pin
                                }.onFailure {
                                    showBanner(
                                        context.getString(
                                            R.string.power_ext_wifi_start_error_fmt,
                                            it.message.orEmpty()
                                        ),
                                        true
                                    )
                                }
                            }
                        }
                    ) {
                        Text(
                            stringResource(
                                if (serverRunning) R.string.power_ext_wifi_stop
                                else R.string.power_ext_wifi_start
                            )
                        )
                    }
                }

                PowerToolPage.SYNC -> {
                    // Schedule constraint toggles
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = syncWifiOnly,
                            onClick = {
                                val next = !syncWifiOnly
                                syncWifiOnly = next
                                syncPrefs.edit().putBoolean(KEY_SYNC_WIFI_ONLY, next).apply()
                                FolderSyncWorker.schedulePeriodicSync(context, 24L, next, syncRequireCharging)
                                showBanner(context.getString(R.string.power_ext_sync_constraints_updated), false)
                            },
                            label = { Text(stringResource(R.string.sync_ext_schedule_wifi_only)) }
                        )
                        FilterChip(
                            selected = syncRequireCharging,
                            onClick = {
                                val next = !syncRequireCharging
                                syncRequireCharging = next
                                syncPrefs.edit().putBoolean(KEY_SYNC_REQUIRE_CHARGING, next).apply()
                                FolderSyncWorker.schedulePeriodicSync(context, 24L, syncWifiOnly, next)
                                showBanner(context.getString(R.string.power_ext_sync_constraints_updated), false)
                            },
                            label = { Text(stringResource(R.string.sync_ext_schedule_charging)) }
                        )
                    }

                    syncRules.forEach { rule ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(colors.card)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(rule.name, fontWeight = FontWeight.SemiBold, color = colors.text)
                                Text(
                                    stringResource(scheduleLabelRes(rule.schedule)),
                                    fontSize = 12.sp,
                                    color = colors.accent
                                )
                            }
                            Text(
                                "${rule.sourcePath} → ${rule.destPath}",
                                fontSize = 12.sp,
                                lineHeight = 16.5.sp,
                                color = colors.muted
                            )
                            Text(
                                stringResource(strategyLabelRes(rule.conflictStrategy)),
                                fontSize = 12.sp,
                                color = colors.muted
                            )
                            if (rule.lastSummary.isNotBlank()) {
                                Text(
                                    stringResource(R.string.power_last_sync_fmt, rule.lastSummary),
                                    fontSize = 12.sp,
                                    lineHeight = 16.5.sp,
                                    color = ExpressiveColors.OrionGreen,
                                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(enabled = !syncBusy, onClick = {
                                    syncBusy = true
                                    scope.launch {
                                        val report = FolderSyncEngine.runSync(rule, dryRun = true)
                                        syncBusy = false
                                        showBanner(
                                            context.getString(R.string.power_ext_sync_preview_fmt, report.summary()),
                                            false
                                        )
                                    }
                                }) { Text(stringResource(R.string.preview), fontSize = 12.sp) }
                                Button(enabled = !syncBusy, onClick = {
                                    syncBusy = true
                                    scope.launch {
                                        val report = FolderSyncEngine.runSync(context, rule, dryRun = false)
                                        val updated = syncRules.map {
                                            if (it.id == rule.id) it.copy(
                                                lastSyncMs = System.currentTimeMillis(),
                                                lastSummary = report.summary()
                                            ) else it
                                        }
                                        syncRules = updated
                                        FolderSyncEngine.saveRules(context, updated)
                                        syncHistory = FolderSyncEngine.getHistory(context)
                                        syncBusy = false
                                        showBanner(
                                            context.getString(R.string.power_ext_sync_synced_fmt, report.summary()),
                                            report.errors > 0
                                        )
                                    }
                                }) { Text(stringResource(R.string.power_sync_now), fontSize = 12.sp) }
                                TextButton(onClick = {
                                    val updated = syncRules.filterNot { it.id == rule.id }
                                    syncRules = updated
                                    FolderSyncEngine.saveRules(context, updated)
                                }) { Text(stringResource(R.string.remove), color = ExpressiveColors.OrionRose, fontSize = 12.sp) }
                            }
                        }
                    }

                    HorizontalDivider()
                    Text(stringResource(R.string.power_add_sync_rule), fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, color = colors.text)
                    OutlinedTextField(value = newRuleName, onValueChange = { newRuleName = it }, label = { Text(stringResource(R.string.name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = newRuleSrc, onValueChange = { newRuleSrc = it }, label = { Text(stringResource(R.string.power_source_folder)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = newRuleDst, onValueChange = { newRuleDst = it }, label = { Text(stringResource(R.string.power_dest_folder)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SyncMode.entries.forEach { m ->
                            FilterChip(
                                selected = newRuleMode == m,
                                onClick = { newRuleMode = m },
                                label = {
                                    Text(
                                        stringResource(
                                            if (m == SyncMode.ONE_WAY) R.string.power_ext_sync_mode_one_way
                                            else R.string.power_ext_sync_mode_mirror
                                        )
                                    )
                                }
                            )
                        }
                        FilterChip(
                            selected = newRuleSchedule == SyncSchedule.DAILY,
                            onClick = {
                                newRuleSchedule = if (newRuleSchedule == SyncSchedule.DAILY) SyncSchedule.WEEKLY else SyncSchedule.DAILY
                            },
                            label = { Text(stringResource(scheduleLabelRes(newRuleSchedule))) }
                        )
                    }
                    Text(
                        stringResource(R.string.sync_ext_conflict_strategy),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.muted
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SyncConflictStrategy.entries.forEach { strategy ->
                            FilterChip(
                                selected = newRuleStrategy == strategy,
                                onClick = { newRuleStrategy = strategy },
                                label = { Text(stringResource(strategyLabelRes(strategy)), fontSize = 12.sp) }
                            )
                        }
                    }
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            if (newRuleSrc.isNotBlank() && newRuleDst.isNotBlank()) {
                                val legacyPolicy = when (newRuleStrategy) {
                                    SyncConflictStrategy.OVERWRITE -> ConflictPolicy.OVERWRITE
                                    SyncConflictStrategy.SKIP -> ConflictPolicy.SKIP_EXISTING
                                    SyncConflictStrategy.KEEP_NEWEST,
                                    SyncConflictStrategy.RENAME -> ConflictPolicy.KEEP_NEWER
                                }
                                val updated = syncRules + FolderSyncRule(
                                    name = newRuleName.ifBlank { context.getString(R.string.power_ext_sync_backup_fallback) },
                                    sourcePath = newRuleSrc.trim(),
                                    destPath = newRuleDst.trim(),
                                    mode = newRuleMode,
                                    conflictPolicy = legacyPolicy,
                                    schedule = newRuleSchedule,
                                    conflictStrategy = newRuleStrategy
                                )
                                syncRules = updated
                                FolderSyncEngine.saveRules(context, updated)
                                showBanner(context.getString(R.string.power_ext_sync_rule_saved), false)
                            }
                        }
                    ) { Text(stringResource(R.string.power_save_rule)) }

                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            stringResource(R.string.sync_ext_history_title),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.5.sp,
                            color = colors.text
                        )
                        if (syncHistory.isNotEmpty()) {
                            TextButton(onClick = {
                                FolderSyncEngine.clearHistory(context)
                                syncHistory = emptyList()
                                showBanner(context.getString(R.string.power_ext_sync_history_cleared), false)
                            }) {
                                Text(stringResource(R.string.sync_ext_history_clear), fontSize = 12.sp)
                            }
                        }
                    }
                    if (syncHistory.isEmpty()) {
                        Text(
                            stringResource(R.string.sync_ext_history_empty),
                            fontSize = 12.sp,
                            color = colors.muted
                        )
                    } else {
                        val formatter = remember {
                            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                        }
                        syncHistory.take(10).forEach { entry ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(colors.card)
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        entry.ruleName,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.text,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        formatter.format(Date(entry.timestampMs)),
                                        fontSize = 12.sp,
                                        color = colors.muted,
                                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                                    )
                                }
                                Text(
                                    entry.summary,
                                    fontSize = 12.sp,
                                    lineHeight = 16.5.sp,
                                    color = if (entry.errors > 0) ExpressiveColors.OrionRose else ExpressiveColors.OrionGreen,
                                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                                )
                            }
                        }
                    }
                }

                PowerToolPage.ENCRYPTED_ZIP -> {
                    OutlinedTextField(value = zipName, onValueChange = { zipName = it }, label = { Text(stringResource(R.string.power_archive_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        value = zipPassword,
                        onValueChange = { zipPassword = it },
                        label = { Text(stringResource(R.string.power_aes_password_opt)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        enabled = !zipBusy,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { zipFilesPicker.launch(arrayOf("*/*")) }
                    ) {
                        if (zipBusy) ExpressiveCircularLoader(size = 16.dp, color = Color.White)
                        else Text(stringResource(R.string.power_select_create_zip))
                    }
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}

@Composable
internal fun SheetStatusBanner(
    message: String?,
    isError: Boolean = false,
    onDismiss: () -> Unit = {}
) {
    val colors = ExpressiveTheme.colors
    LaunchedEffect(message, isError) {
        if (message != null) {
            delay(2800L)
            onDismiss()
        }
    }
    AnimatedVisibility(
        visible = message != null,
        enter = fadeIn(tween(180)) + expandVertically(tween(220)),
        exit = fadeOut(tween(180)) + shrinkVertically(tween(200))
    ) {
        if (message != null) {
            val accent = if (isError) ExpressiveColors.OrionRose else ExpressiveColors.OrionGreen
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(accent.copy(alpha = 0.14f))
                    .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (isError) Icons.Outlined.ErrorOutline else Icons.Outlined.CheckCircle,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = message,
                    fontSize = 12.5.sp,
                    lineHeight = 17.5.sp,
                    fontFamily = LocalAppFont.current,
                    color = colors.text,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

private fun scheduleLabelRes(schedule: SyncSchedule): Int = when (schedule) {
    SyncSchedule.OFF -> R.string.power_ext_sync_schedule_manual
    SyncSchedule.DAILY -> R.string.power_ext_sync_schedule_daily
    SyncSchedule.WEEKLY -> R.string.power_ext_sync_schedule_weekly
}

private fun strategyLabelRes(strategy: SyncConflictStrategy): Int = when (strategy) {
    SyncConflictStrategy.KEEP_NEWEST -> R.string.sync_ext_conflict_keep_newest
    SyncConflictStrategy.OVERWRITE -> R.string.sync_ext_conflict_overwrite
    SyncConflictStrategy.RENAME -> R.string.sync_ext_conflict_rename
    SyncConflictStrategy.SKIP -> R.string.sync_ext_conflict_skip
}

private fun resolveDisplayName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
        } else {
            null
        }
    }
}.getOrNull()

private fun sanitizeAndDeduplicateFileName(rawName: String, usedNames: MutableSet<String>): String {
    val cleaned = rawName
        .replace(Regex("[/\\\\:*?\"<>|\\u0000]"), "_")
        .trim()
        .ifBlank { "file" }
    if (usedNames.add(cleaned)) return cleaned

    val dotIdx = cleaned.lastIndexOf('.')
    val base = if (dotIdx > 0) cleaned.substring(0, dotIdx) else cleaned
    val ext = if (dotIdx > 0) cleaned.substring(dotIdx) else ""
    var counter = 1
    while (true) {
        val candidate = "$base ($counter)$ext"
        if (usedNames.add(candidate)) return candidate
        counter++
    }
}

@Composable
private fun PowerToolTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    onClick: () -> Unit
) {
    val colors = ExpressiveTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(colors.card)
            .border(1.dp, colors.line.copy(alpha = colors.lineAlpha), RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, fontFamily = LocalAppFont.current, color = colors.text)
            Text(
                subtitle,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                fontFamily = LocalAppFont.current,
                color = colors.muted,
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
            )
        }
        Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = colors.muted)
    }
}
