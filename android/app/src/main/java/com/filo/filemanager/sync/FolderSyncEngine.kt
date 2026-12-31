package com.filo.filemanager.sync

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class SyncMode(val label: String) {
    ONE_WAY("One-way backup"),
    MIRROR("Mirror (remove extras)")
}

enum class ConflictPolicy(val label: String) {
    KEEP_NEWER("Keep newer"),
    OVERWRITE("Always overwrite"),
    SKIP_EXISTING("Skip existing")
}

enum class SyncConflictStrategy(val label: String) {
    KEEP_NEWEST("Keep newest"),
    OVERWRITE("Always overwrite"),
    RENAME("Rename copy"),
    SKIP("Skip existing")
}

enum class SyncSchedule(val label: String, val hours: Long) {
    OFF("Manual only", 0L),
    DAILY("Daily", 24L),
    WEEKLY("Weekly", 168L)
}

data class FolderSyncRule(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val sourcePath: String,
    val destPath: String,
    val mode: SyncMode = SyncMode.ONE_WAY,
    val conflictPolicy: ConflictPolicy = ConflictPolicy.KEEP_NEWER,
    val schedule: SyncSchedule = SyncSchedule.OFF,
    val lastSyncMs: Long = 0L,
    val lastSummary: String = "",
    val conflictStrategy: SyncConflictStrategy = SyncConflictStrategy.KEEP_NEWEST,
    val enabled: Boolean = true
)

data class SyncReport(
    val toCopy: Int,
    val toUpdate: Int,
    val toSkip: Int,
    val toDelete: Int,
    val bytesTransferred: Long,
    val errors: Int = 0
) {
    fun summary(): String = buildString {
        append("$toCopy copied, $toUpdate updated, $toSkip skipped")
        if (toDelete > 0) append(", $toDelete removed")
        if (errors > 0) append(", $errors errors")
    }
}

data class SyncHistoryEntry(
    val id: String = UUID.randomUUID().toString(),
    val ruleId: String,
    val ruleName: String,
    val timestampMs: Long,
    val durationMs: Long,
    val copied: Int,
    val updated: Int,
    val skipped: Int,
    val deleted: Int,
    val bytesTransferred: Long,
    val errors: Int,
    val summary: String,
    val conflictStrategy: SyncConflictStrategy = SyncConflictStrategy.KEEP_NEWEST
)

object FolderSyncEngine {
    private const val PREFS_NAME = "filo_folder_sync"
    private const val KEY_RULES = "sync_rules_json"
    private const val KEY_HISTORY = "sync_history_json"
    private const val MAX_HISTORY_ENTRIES = 50

    fun loadRules(context: Context): List<FolderSyncRule> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_RULES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val conflictPolicy = runCatching { ConflictPolicy.valueOf(o.optString("conflict")) }
                        .getOrDefault(ConflictPolicy.KEEP_NEWER)
                    val parsedStrategy = o.optString("conflictStrategy", "")
                        .takeIf { it.isNotBlank() }
                        ?.let { rawStrategy ->
                            runCatching { SyncConflictStrategy.valueOf(rawStrategy) }.getOrNull()
                        }
                    add(
                        FolderSyncRule(
                            id = o.optString("id", UUID.randomUUID().toString()),
                            name = o.optString("name", "Backup"),
                            sourcePath = o.optString("src"),
                            destPath = o.optString("dst"),
                            mode = runCatching { SyncMode.valueOf(o.optString("mode")) }.getOrDefault(SyncMode.ONE_WAY),
                            conflictPolicy = conflictPolicy,
                            schedule = runCatching { SyncSchedule.valueOf(o.optString("schedule")) }.getOrDefault(SyncSchedule.OFF),
                            lastSyncMs = o.optLong("lastSyncMs", 0L),
                            lastSummary = o.optString("lastSummary", ""),
                            conflictStrategy = parsedStrategy ?: conflictPolicy.toStrategy(),
                            enabled = o.optBoolean("enabled", true)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveRules(context: Context, rules: List<FolderSyncRule>) {
        persistRules(context, rules)
        rescheduleWorker(context, rules)
    }

    internal fun persistRules(context: Context, rules: List<FolderSyncRule>) {
        val arr = JSONArray()
        rules.forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("name", r.name)
                    put("src", r.sourcePath)
                    put("dst", r.destPath)
                    put("mode", r.mode.name)
                    put("conflict", r.conflictPolicy.name)
                    put("conflictStrategy", r.conflictStrategy.name)
                    put("schedule", r.schedule.name)
                    put("lastSyncMs", r.lastSyncMs)
                    put("lastSummary", r.lastSummary)
                    put("enabled", r.enabled)
                }
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RULES, arr.toString())
            .apply()
    }

    fun rescheduleWorker(context: Context, rules: List<FolderSyncRule>) {
        val minHours = rules
            .filter { it.enabled && it.schedule != SyncSchedule.OFF }
            .map { it.schedule.hours }
            .filter { it > 0L }
            .minOrNull()
        if (minHours == null) {
            FolderSyncWorker.cancelPeriodicSync(context)
        } else {
            FolderSyncWorker.schedulePeriodicSync(context, minHours)
        }
    }

    fun getHistory(context: Context): List<SyncHistoryEntry> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_HISTORY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        SyncHistoryEntry(
                            id = o.optString("id", UUID.randomUUID().toString()),
                            ruleId = o.optString("ruleId", ""),
                            ruleName = o.optString("ruleName", "Backup"),
                            timestampMs = o.optLong("timestampMs", 0L),
                            durationMs = o.optLong("durationMs", 0L),
                            copied = o.optInt("copied", 0),
                            updated = o.optInt("updated", 0),
                            skipped = o.optInt("skipped", 0),
                            deleted = o.optInt("deleted", 0),
                            bytesTransferred = o.optLong("bytesTransferred", 0L),
                            errors = o.optInt("errors", 0),
                            summary = o.optString("summary", ""),
                            conflictStrategy = runCatching {
                                SyncConflictStrategy.valueOf(o.optString("conflictStrategy"))
                            }.getOrDefault(SyncConflictStrategy.KEEP_NEWEST)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun clearHistory(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_HISTORY)
            .apply()
    }

    fun recordHistory(context: Context, entry: SyncHistoryEntry) {
        val merged = (listOf(entry) + getHistory(context)).take(MAX_HISTORY_ENTRIES)
        val arr = JSONArray()
        merged.forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("id", e.id)
                    put("ruleId", e.ruleId)
                    put("ruleName", e.ruleName)
                    put("timestampMs", e.timestampMs)
                    put("durationMs", e.durationMs)
                    put("copied", e.copied)
                    put("updated", e.updated)
                    put("skipped", e.skipped)
                    put("deleted", e.deleted)
                    put("bytesTransferred", e.bytesTransferred)
                    put("errors", e.errors)
                    put("summary", e.summary)
                    put("conflictStrategy", e.conflictStrategy.name)
                }
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HISTORY, arr.toString())
            .apply()
    }

    suspend fun runSync(context: Context, rule: FolderSyncRule, dryRun: Boolean = false): SyncReport {
        val startMs = System.currentTimeMillis()
        val report = runSync(rule, dryRun)
        if (!dryRun) {
            val finishedMs = System.currentTimeMillis()
            recordHistory(
                context,
                SyncHistoryEntry(
                    ruleId = rule.id,
                    ruleName = rule.name,
                    timestampMs = finishedMs,
                    durationMs = (finishedMs - startMs).coerceAtLeast(0L),
                    copied = report.toCopy,
                    updated = report.toUpdate,
                    skipped = report.toSkip,
                    deleted = report.toDelete,
                    bytesTransferred = report.bytesTransferred,
                    errors = report.errors,
                    summary = report.summary(),
                    conflictStrategy = resolveStrategy(rule)
                )
            )
        }
        return report
    }

    suspend fun runSync(rule: FolderSyncRule, dryRun: Boolean = false): SyncReport = withContext(Dispatchers.IO) {
        val srcRoot = File(rule.sourcePath)
        val dstRoot = File(rule.destPath)
        if (!srcRoot.exists() || !srcRoot.isDirectory) {
            return@withContext SyncReport(0, 0, 0, 0, 0L, errors = 1)
        }
        if (!dryRun && !dstRoot.exists()) dstRoot.mkdirs()

        val strategy = resolveStrategy(rule)
        var toCopy = 0
        var toUpdate = 0
        var toSkip = 0
        var toDelete = 0
        var bytes = 0L
        var errors = 0
        val seenRelative = HashSet<String>()

        srcRoot.walkTopDown().forEach { src ->
            if (src == srcRoot) return@forEach
            val rel = src.relativeTo(srcRoot).path
            seenRelative.add(rel)
            val dst = File(dstRoot, rel)
            if (src.isDirectory) {
                if (!dryRun && !dst.exists()) dst.mkdirs()
                return@forEach
            }
            if (!dst.exists()) {
                toCopy++
                bytes += src.length()
                if (!dryRun) {
                    runCatching {
                        dst.parentFile?.mkdirs()
                        src.copyTo(dst, overwrite = true)
                        dst.setLastModified(src.lastModified())
                    }.onFailure { errors++ }
                }
            } else {
                when (strategy) {
                    SyncConflictStrategy.RENAME -> {
                        val differs = kotlin.math.abs(src.lastModified() - dst.lastModified()) > 1000L ||
                            src.length() != dst.length()
                        if (differs) {
                            val renamed = nextAvailableSibling(dst)
                            seenRelative.add(renamed.relativeTo(dstRoot).path)
                            toCopy++
                            bytes += src.length()
                            if (!dryRun) {
                                runCatching {
                                    renamed.parentFile?.mkdirs()
                                    src.copyTo(renamed, overwrite = false)
                                    renamed.setLastModified(src.lastModified())
                                }.onFailure { errors++ }
                            }
                        } else {
                            toSkip++
                        }
                    }
                    SyncConflictStrategy.KEEP_NEWEST,
                    SyncConflictStrategy.OVERWRITE,
                    SyncConflictStrategy.SKIP -> {
                        val shouldUpdate = when (strategy) {
                            SyncConflictStrategy.KEEP_NEWEST -> src.lastModified() > dst.lastModified() + 1000L || src.length() != dst.length()
                            SyncConflictStrategy.OVERWRITE -> true
                            SyncConflictStrategy.SKIP -> false
                            SyncConflictStrategy.RENAME -> false
                        }
                        if (shouldUpdate) {
                            toUpdate++
                            bytes += src.length()
                            if (!dryRun) {
                                runCatching {
                                    src.copyTo(dst, overwrite = true)
                                    dst.setLastModified(src.lastModified())
                                }.onFailure { errors++ }
                            }
                        } else {
                            toSkip++
                        }
                    }
                }
            }
        }

        if (rule.mode == SyncMode.MIRROR && dstRoot.exists()) {
            dstRoot.walkBottomUp().forEach { dst ->
                if (dst == dstRoot) return@forEach
                val rel = dst.relativeTo(dstRoot).path
                if (rel !in seenRelative) {
                    toDelete++
                    if (!dryRun) {
                        runCatching { dst.deleteRecursively() }.onFailure { errors++ }
                    }
                }
            }
        }

        SyncReport(toCopy, toUpdate, toSkip, toDelete, bytes, errors)
    }

    private fun resolveStrategy(rule: FolderSyncRule): SyncConflictStrategy =
        if (rule.conflictStrategy != SyncConflictStrategy.KEEP_NEWEST) {
            rule.conflictStrategy
        } else {
            rule.conflictPolicy.toStrategy()
        }

    private fun ConflictPolicy.toStrategy(): SyncConflictStrategy = when (this) {
        ConflictPolicy.KEEP_NEWER -> SyncConflictStrategy.KEEP_NEWEST
        ConflictPolicy.OVERWRITE -> SyncConflictStrategy.OVERWRITE
        ConflictPolicy.SKIP_EXISTING -> SyncConflictStrategy.SKIP
    }

    private fun nextAvailableSibling(target: File): File {
        val parent = target.parentFile ?: File(".")
        val base = target.nameWithoutExtension
        val ext = target.extension
        var index = 1
        while (true) {
            val candidateName = if (ext.isNotEmpty()) "$base ($index).$ext" else "$base ($index)"
            val candidate = File(parent, candidateName)
            if (!candidate.exists()) return candidate
            index++
        }
    }
}
