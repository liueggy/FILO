package com.filo.filemanager.search

import android.content.Context
import com.filo.filemanager.ui.PdfToolsHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.coroutines.coroutineContext

object FileSearchEngine {

    private const val REGEX_PREFIX = "regex:"
    private const val MIN_QUERY_LENGTH = 2
    private const val ELLIPSIS = "…"

    private val textExts = setOf(
        "txt", "md", "json", "xml", "yaml", "yml", "csv", "tsv", "log",
        "kt", "java", "py", "js", "ts", "html", "htm", "css", "ini",
        "conf", "properties", "toml", "sh", "sql", "c", "cpp", "h", "rs", "go"
    )

    /**
     * Parses a search query for an optional `regex:` prefix.
     * Returns `(regex, isInvalid)`.
     */
    fun parseRegex(needle: String): Pair<Regex?, Boolean> {
        val trimmed = needle.trim()
        if (!trimmed.startsWith(REGEX_PREFIX, ignoreCase = true)) {
            return null to false
        }
        val pattern = trimmed.substring(REGEX_PREFIX.length)
        if (pattern.isEmpty()) {
            return null to true
        }
        return try {
            Regex(pattern, RegexOption.IGNORE_CASE) to false
        } catch (_: Exception) {
            null to true
        }
    }

    /**
     * Finds the first match in [line] and returns a centered snippet capped at [maxSnippetChars].
     */
    fun findSnippet(
        line: String,
        needle: String,
        regex: Regex? = null,
        maxSnippetChars: Int = 120
    ): SnippetHit? {
        if (line.isEmpty() || maxSnippetChars <= 0) return null
        val normalized = line.replace('\t', ' ').replace('\r', ' ')
        val start: Int
        val end: Int
        if (regex != null) {
            val match = regex.find(normalized) ?: return null
            start = match.range.first
            end = match.range.last + 1
        } else {
            if (needle.isEmpty()) return null
            val idx = normalized.indexOf(needle, ignoreCase = true)
            if (idx < 0) return null
            start = idx
            end = idx + needle.length
        }

        if (normalized.length <= maxSnippetChars) {
            return SnippetHit(normalized, start, end)
        }

        val matchLen = (end - start).coerceAtLeast(1)
        val windowBudget = (maxSnippetChars - 2).coerceAtLeast(1) // reserve up to 2 ellipsis chars
        val contextBudget = (windowBudget - matchLen).coerceAtLeast(0)
        var winStart = (start - contextBudget / 2).coerceAtLeast(0)
        var winEnd = (winStart + windowBudget).coerceAtMost(normalized.length)
        if (winEnd - winStart < windowBudget) {
            winStart = (winEnd - windowBudget).coerceAtLeast(0)
        }
        if (matchLen > windowBudget) {
            winStart = start
            winEnd = (start + windowBudget).coerceAtMost(normalized.length)
        }

        val prefix = if (winStart > 0) ELLIPSIS else ""
        val suffix = if (winEnd < normalized.length) ELLIPSIS else ""
        val core = normalized.substring(winStart, winEnd)
        val snippet = "$prefix$core$suffix"
        val adjStart = (prefix.length + (start - winStart)).coerceIn(0, snippet.length)
        val adjEnd = (prefix.length + (end - winStart)).coerceIn(adjStart, snippet.length)
        return SnippetHit(snippet, adjStart, adjEnd)
    }

    suspend fun searchContent(
        folderPath: String,
        query: String,
        maxFiles: Int = 250,
        maxPdfFiles: Int = 15,
        maxFileBytes: Long = 2L * 1024L * 1024L,
        includePdf: Boolean = true,
        context: Context? = null
    ): SearchExecutionResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val needle = query.trim()
        if (needle.length < MIN_QUERY_LENGTH) {
            return@withContext SearchExecutionResult(
                stats = SearchResultStats(elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L))
            )
        }
        if (!folderPath.startsWith("/")) {
            return@withContext SearchExecutionResult(
                stats = SearchResultStats(
                    elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L),
                    skippedRemote = true
                )
            )
        }

        val (regex, invalidRegex) = parseRegex(needle)
        if (invalidRegex) {
            return@withContext SearchExecutionResult(
                stats = SearchResultStats(
                    elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L),
                    invalidRegex = true
                )
            )
        }

        val root = File(folderPath)
        if (!root.exists() || !root.isDirectory) {
            return@withContext SearchExecutionResult(
                stats = SearchResultStats(elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L))
            )
        }

        val matchedPaths = LinkedHashSet<String>()
        val contentMatches = LinkedHashMap<String, SearchContentMatch>()
        var textScanned = 0
        var pdfScanned = 0
        var truncated = false
        val stack = ArrayDeque<File>()
        stack.addLast(root)

        val effectiveMaxFiles = maxFiles.coerceAtLeast(0)
        val effectiveMaxPdf = maxPdfFiles.coerceAtLeast(0)

        while (stack.isNotEmpty()) {
            coroutineContext.ensureActive()
            val dir = stack.removeLast()
            val children = try {
                dir.listFiles()
            } catch (_: Exception) {
                null
            } ?: continue

            for (child in children) {
                coroutineContext.ensureActive()
                val name = child.name
                if (name.startsWith(".")) continue
                if (child.isDirectory) {
                    if (name != "Android") stack.addLast(child)
                    continue
                }
                if (!child.isFile || child.length() !in 1L..maxFileBytes) continue

                val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                if (ext in textExts) {
                    if (textScanned >= effectiveMaxFiles) {
                        truncated = true
                        continue
                    }
                    textScanned++
                    val hitMatch = findFirstMatchInTextFile(child, needle, regex)
                    if (hitMatch != null) {
                        matchedPaths.add(child.absolutePath)
                        contentMatches[child.absolutePath] = hitMatch
                    }
                } else if (ext == "pdf" && includePdf && context != null && regex == null) {
                    if (pdfScanned >= effectiveMaxPdf) {
                        truncated = true
                        continue
                    }
                    pdfScanned++
                    val hitPages = runCatching {
                        PdfToolsHelper.searchPdfPages(context, child, needle, maxMatches = 1)
                    }.getOrDefault(emptyList())
                    val firstPage = hitPages.firstOrNull()
                    if (firstPage != null) {
                        val pageNum = firstPage + 1
                        val snippet = "Page $pageNum"
                        matchedPaths.add(child.absolutePath)
                        contentMatches[child.absolutePath] = SearchContentMatch(
                            path = child.absolutePath,
                            lineNumber = pageNum,
                            snippet = snippet,
                            matchStart = 0,
                            matchEnd = 0
                        )
                    }
                }
            }
        }

        val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
        SearchExecutionResult(
            matchedPaths = matchedPaths,
            contentMatches = contentMatches,
            stats = SearchResultStats(
                totalScanned = textScanned + pdfScanned,
                matchCount = matchedPaths.size,
                truncated = truncated,
                elapsedMs = elapsedMs
            )
        )
    }

    private fun findFirstMatchInTextFile(
        file: File,
        needle: String,
        regex: Regex?
    ): SearchContentMatch? = try {
        var found: SearchContentMatch? = null
        file.useLines { lines ->
            var lineNo = 0
            for (line in lines) {
                lineNo++
                val hit = findSnippet(line, needle, regex)
                if (hit != null) {
                    found = SearchContentMatch(
                        path = file.absolutePath,
                        lineNumber = lineNo,
                        snippet = hit.snippet,
                        matchStart = hit.matchStart,
                        matchEnd = hit.matchEnd
                    )
                    break
                }
            }
        }
        found
    } catch (_: Exception) {
        null
    }
}
