package com.filo.filemanager.search

import com.filo.filemanager.ui.expressive.SmartSearchFilter

enum class SearchScope {
    CURRENT_FOLDER,
    SUBFOLDERS
}

data class SearchContentMatch(
    val path: String,
    val lineNumber: Int,
    val snippet: String,
    val matchStart: Int,
    val matchEnd: Int
)

data class SearchResultStats(
    val totalScanned: Int = 0,
    val matchCount: Int = 0,
    val truncated: Boolean = false,
    val elapsedMs: Long = 0L,
    val invalidRegex: Boolean = false,
    val skippedRemote: Boolean = false
)

data class SearchExecutionResult(
    val matchedPaths: Set<String> = emptySet(),
    val contentMatches: Map<String, SearchContentMatch> = emptyMap(),
    val stats: SearchResultStats = SearchResultStats()
)

data class SavedSearchPreset(
    val id: String,
    val name: String,
    val query: String = "",
    val filter: SmartSearchFilter
)

data class SnippetHit(
    val snippet: String,
    val matchStart: Int,
    val matchEnd: Int
)
