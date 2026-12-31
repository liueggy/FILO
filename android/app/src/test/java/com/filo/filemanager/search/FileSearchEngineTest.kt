package com.filo.filemanager.search

import com.filo.filemanager.FileItem
import com.filo.filemanager.ui.expressive.SmartSearchFilter
import com.filo.filemanager.ui.expressive.SmartSearchHelper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FileSearchEngineTest {

    @Test
    fun parseRegex_handlesPlainValidAndInvalidPatterns() {
        val (plainRegex, plainInvalid) = FileSearchEngine.parseRegex("invoice 2026")
        assertNull(plainRegex)
        assertFalse(plainInvalid)

        val (validRegex, validInvalid) = FileSearchEngine.parseRegex("regex:inv-\\d+")
        assertNotNull(validRegex)
        assertFalse(validInvalid)
        assertTrue(validRegex!!.containsMatchIn("INV-42"))

        val (badRegex, badInvalid) = FileSearchEngine.parseRegex("regex:[unclosed")
        assertNull(badRegex)
        assertTrue(badInvalid)
    }

    @Test
    fun findSnippet_handlesPlainRegexTruncationAndNoMatch() {
        // Case-insensitive plain match
        val plain = FileSearchEngine.findSnippet(
            line = "Hello World from FILO Search",
            needle = "filo",
            regex = null,
            maxSnippetChars = 120
        )
        assertNotNull(plain)
        assertEquals("FILO", plain!!.snippet.substring(plain.matchStart, plain.matchEnd))

        // Regex match
        val regex = Regex("err-\\d+", RegexOption.IGNORE_CASE)
        val regexHit = FileSearchEngine.findSnippet(
            line = "Status ok then ERR-404 happened at runtime",
            needle = "regex:err-\\d+",
            regex = regex,
            maxSnippetChars = 120
        )
        assertNotNull(regexHit)
        assertEquals("ERR-404", regexHit!!.snippet.substring(regexHit.matchStart, regexHit.matchEnd))

        // Long line centering & truncation within maxSnippetChars
        val longLine = "a".repeat(200) + "NEEDLE_TOKEN" + "b".repeat(200)
        val truncated = FileSearchEngine.findSnippet(
            line = longLine,
            needle = "needle_token",
            regex = null,
            maxSnippetChars = 60
        )
        assertNotNull(truncated)
        assertTrue(truncated!!.snippet.length <= 60)
        assertTrue(truncated.snippet.contains("NEEDLE_TOKEN"))
        assertEquals("NEEDLE_TOKEN", truncated.snippet.substring(truncated.matchStart, truncated.matchEnd))

        // No match returns null
        assertNull(
            FileSearchEngine.findSnippet(
                line = "Nothing relevant here",
                needle = "missing_keyword",
                regex = null,
                maxSnippetChars = 120
            )
        )
    }

    @Test
    fun smartSearchFilterItems_filtersBySizeAgeExtensionAndExcludesFolders() {
        val now = 1_750_000_000_000L
        val dayMs = 86_400_000L
        val items = listOf(
            FileItem(1, "/root/report.pdf", "report.pdf", "pdf", "PDF", "12 MB", "", "Local", sizeBytes = 12_000_000L, lastModified = now - dayMs),
            FileItem(2, "/root/photo.png", "photo.png", "image", "Image", "500 KB", "", "Local", sizeBytes = 500_000L, lastModified = now - 15 * dayMs),
            FileItem(3, "/root/clip.mp4", "clip.mp4", "video", "Video", "25 MB", "", "Local", sizeBytes = 25_000_000L, lastModified = now - 2 * dayMs),
            FileItem(4, "/root/app.apk", "app.apk", "apk", "APK", "8 MB", "", "Local", sizeBytes = 8_000_000L, lastModified = now - 4 * dayMs),
            FileItem(5, "/root/notes", "notes", "folder", "Folder", "", "", "Local", sizeBytes = 0L, lastModified = now)
        )

        // Size threshold excludes small files and folders
        val large = SmartSearchHelper.filterItems(items, SmartSearchFilter(minSizeBytes = 10_000_000L), now)
        assertEquals(listOf("report.pdf", "clip.mp4"), large.map { it.name })

        // Age cutoff keeps recently modified items including folders
        val recent = SmartSearchHelper.filterItems(items, SmartSearchFilter(maxAgeDays = 3), now)
        assertEquals(listOf("report.pdf", "clip.mp4", "notes"), recent.map { it.name })

        // Extension groups exclude folders
        assertEquals(
            listOf("report.pdf"),
            SmartSearchHelper.filterItems(items, SmartSearchFilter(extensionGroup = "doc"), now).map { it.name }
        )
        assertEquals(
            listOf("photo.png"),
            SmartSearchHelper.filterItems(items, SmartSearchFilter(extensionGroup = "image"), now).map { it.name }
        )
        assertEquals(
            listOf("clip.mp4"),
            SmartSearchHelper.filterItems(items, SmartSearchFilter(extensionGroup = "video"), now).map { it.name }
        )
        assertEquals(
            listOf("app.apk"),
            SmartSearchHelper.filterItems(items, SmartSearchFilter(extensionGroup = "apk"), now).map { it.name }
        )
    }

    @Test
    fun searchContent_matchesLineSkipsHiddenHandlesTruncationInvalidRegexAndRemotePaths() = runBlocking {
        val tempDir = Files.createTempDirectory("filo-search-engine-test").toFile()
        try {
            val matchFile = File(tempDir, "notes.txt").apply {
                writeText("first line\nsecond line has TargetPhrase here\nthird line")
            }
            File(tempDir, ".hidden.txt").apply {
                writeText("TargetPhrase inside hidden file should be skipped")
            }
            File(tempDir, "extra1.txt").writeText("other content")
            File(tempDir, "extra2.txt").writeText("other content")

            // Plain text match with 1-based lineNumber and hidden file skipped
            val result = FileSearchEngine.searchContent(
                folderPath = tempDir.absolutePath,
                query = "targetphrase",
                maxFiles = 50,
                includePdf = false,
                context = null
            )
            assertFalse(result.stats.invalidRegex)
            assertFalse(result.stats.skippedRemote)
            assertFalse(result.stats.truncated)
            assertEquals(setOf(matchFile.absolutePath), result.matchedPaths)
            val hit = result.contentMatches[matchFile.absolutePath]
            assertNotNull(hit)
            assertEquals(2, hit!!.lineNumber)
            assertEquals("TargetPhrase", hit.snippet.substring(hit.matchStart, hit.matchEnd))

            // Truncation when maxFiles is smaller than total searchable files
            val truncatedResult = FileSearchEngine.searchContent(
                folderPath = tempDir.absolutePath,
                query = "targetphrase",
                maxFiles = 1,
                includePdf = false,
                context = null
            )
            assertTrue(truncatedResult.stats.truncated)
            assertEquals(1, truncatedResult.stats.totalScanned)

            // Invalid regex sets stats.invalidRegex == true
            val invalidRegexResult = FileSearchEngine.searchContent(
                folderPath = tempDir.absolutePath,
                query = "regex:[broken",
                maxFiles = 50,
                includePdf = false,
                context = null
            )
            assertTrue(invalidRegexResult.stats.invalidRegex)
            assertTrue(invalidRegexResult.matchedPaths.isEmpty())

            // Non-local path sets stats.skippedRemote == true
            val remoteResult = FileSearchEngine.searchContent(
                folderPath = "drive://folder/12345",
                query = "targetphrase",
                maxFiles = 50,
                includePdf = false,
                context = null
            )
            assertTrue(remoteResult.stats.skippedRemote)
            assertTrue(remoteResult.matchedPaths.isEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
