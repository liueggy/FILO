package com.filo.filemanager.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.net.Uri
import android.os.Environment
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Pure-offline PDF utilities backed by already-bundled pdfbox-android:
 * - Page-by-page text search
 * - Merge multiple PDFs
 * - Split / extract page range (1-based syntax like "1-3,5")
 * - Delete pages
 * - Rotate pages / reorder
 * - Text watermark (diagonal semi-transparent across all pages)
 * - Images → PDF
 * - Freehand signature / annotation stamp onto a PDF page
 */
object PdfToolsHelper {

    private fun ensureInit(context: Context) {
        try {
            PDFBoxResourceLoader.init(context.applicationContext)
        } catch (_: Exception) {
        }
    }

    private fun defaultOutputDir(): File {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
            "FILO_PDF"
        )
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** Returns 0-based page indices whose text contains [query] (case-insensitive). */
    suspend fun searchPdfPages(
        context: Context,
        pdfFile: File,
        query: String,
        maxMatches: Int = 200
    ): List<Int> = withContext(Dispatchers.IO) {
        val needle = query.trim()
        if (needle.isEmpty() || !pdfFile.exists()) return@withContext emptyList()
        ensureInit(context)
        val matched = ArrayList<Int>()
        var doc: PDDocument? = null
        try {
            doc = PDDocument.load(pdfFile)
            val total = doc.numberOfPages
            val stripper = PDFTextStripper()
            for (i in 1..total) {
                if (!isActive || matched.size >= maxMatches) break
                stripper.startPage = i
                stripper.endPage = i
                val text = stripper.getText(doc)
                if (text.contains(needle, ignoreCase = true)) {
                    matched.add(i - 1)
                }
            }
        } catch (_: Exception) {
        } finally {
            try { doc?.close() } catch (_: Exception) {}
        }
        matched
    }

    /** Parse 1-based page specification like "1-3, 5, 7-9" into sorted 0-based indices. */
    fun parsePageRanges(spec: String, pageCount: Int): List<Int> {
        if (pageCount <= 0) return emptyList()
        val result = LinkedHashSet<Int>()
        spec.split(',').forEach { part ->
            val token = part.trim()
            if (token.isEmpty()) return@forEach
            if (token.contains('-')) {
                val bounds = token.split('-', limit = 2)
                val start = bounds.getOrNull(0)?.trim()?.toIntOrNull()
                val end = bounds.getOrNull(1)?.trim()?.toIntOrNull()
                if (start != null && end != null) {
                    val lo = minOf(start, end).coerceIn(1, pageCount)
                    val hi = maxOf(start, end).coerceIn(1, pageCount)
                    for (p in lo..hi) result.add(p - 1)
                }
            } else {
                token.toIntOrNull()?.let { p ->
                    if (p in 1..pageCount) result.add(p - 1)
                }
            }
        }
        return result.toList()
    }

    suspend fun extractPages(
        context: Context,
        sourceFile: File,
        zeroBasedPages: List<Int>,
        outputName: String? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(zeroBasedPages.isNotEmpty()) { "No valid pages selected." }
            ensureInit(context)
            PDDocument.load(sourceFile).use { src ->
                PDDocument().use { dst ->
                    for (idx in zeroBasedPages) {
                        if (idx in 0 until src.numberOfPages) {
                            dst.importPage(src.getPage(idx))
                        }
                    }
                    val base = sourceFile.nameWithoutExtension
                    val out = File(defaultOutputDir(), outputName ?: "${base}_extracted_${System.currentTimeMillis() % 10000}.pdf")
                    dst.save(out)
                    out
                }
            }
        }
    }

    suspend fun rotatePdfPages(
        context: Context,
        sourceFile: File,
        degreesDelta: Int,
        zeroBasedPages: List<Int>? = null // null = all pages
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            ensureInit(context)
            PDDocument.load(sourceFile).use { doc ->
                val targets = zeroBasedPages ?: (0 until doc.numberOfPages).toList()
                for (idx in targets) {
                    if (idx in 0 until doc.numberOfPages) {
                        val page = doc.getPage(idx)
                        page.rotation = (page.rotation + degreesDelta) % 360
                    }
                }
                val base = sourceFile.nameWithoutExtension
                val out = File(defaultOutputDir(), "${base}_rotated_${System.currentTimeMillis() % 10000}.pdf")
                doc.save(out)
                out
            }
        }
    }

    suspend fun reorderPdfPages(
        context: Context,
        sourceFile: File,
        newZeroBasedOrder: List<Int>
    ): Result<File> = extractPages(
        context = context,
        sourceFile = sourceFile,
        zeroBasedPages = newZeroBasedOrder,
        outputName = "${sourceFile.nameWithoutExtension}_reordered_${System.currentTimeMillis() % 10000}.pdf"
    )

    suspend fun mergePdfs(
        context: Context,
        firstFile: File,
        additionalUris: List<Uri>
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(additionalUris.isNotEmpty()) { "Pick at least one PDF to merge." }
            ensureInit(context)
            val tempInputs = mutableListOf<File>()
            try {
                val merger = PDFMergerUtility()
                val out = File(defaultOutputDir(), "${firstFile.nameWithoutExtension}_merged_${System.currentTimeMillis() % 10000}.pdf")
                merger.destinationFileName = out.absolutePath
                merger.addSource(firstFile)
                additionalUris.forEachIndexed { idx, uri ->
                    val tmp = File(context.cacheDir, "merge_in_${idx}_${System.currentTimeMillis()}.pdf")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(tmp).use { output -> input.copyTo(output) }
                    } ?: error("Could not read selected PDF #$idx")
                    tempInputs.add(tmp)
                    merger.addSource(tmp)
                }
                merger.mergeDocuments(MemoryUsageSetting.setupTempFileOnly())
                out
            } finally {
                tempInputs.forEach { runCatching { it.delete() } }
            }
        }
    }

    suspend fun imagesToPdf(
        context: Context,
        imageUris: List<Uri>,
        outputBaseName: String = "images"
    ): Result<File> = imagesToPdf(
        context = context,
        imageUris = imageUris,
        outputFile = File(defaultOutputDir(), "${outputBaseName}_${System.currentTimeMillis() % 10000}.pdf")
    )

    suspend fun imagesToPdf(
        context: Context,
        imageUris: List<Uri>,
        outputFile: File
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(imageUris.isNotEmpty()) { "Select at least one image." }
            ensureInit(context)
            outputFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
            PDDocument().use { doc ->
                for (uri in imageUris) {
                    val bitmap = context.contentResolver.openInputStream(uri)?.use { input ->
                        BitmapFactory.decodeStream(input)
                    } ?: continue
                    val pageRect = PDRectangle(bitmap.width.toFloat(), bitmap.height.toFloat())
                    val page = PDPage(pageRect)
                    doc.addPage(page)
                    val pdImage = JPEGFactory.createFromImage(doc, bitmap, 0.88f)
                    PDPageContentStream(doc, page).use { cs ->
                        cs.drawImage(pdImage, 0f, 0f, pageRect.width, pageRect.height)
                    }
                    bitmap.recycle()
                }
                require(doc.numberOfPages > 0) { "No valid images could be decoded." }
                doc.save(outputFile)
                outputFile
            }
        }
    }

    /** Remove the specified 0-based pages from [sourceFile] and save a new copy in `Documents/FILO_PDF`. */
    suspend fun deletePages(
        context: Context,
        sourceFile: File,
        zeroBasedPagesToDelete: List<Int>,
        outputName: String? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val toDelete = zeroBasedPagesToDelete.toSet()
            require(toDelete.isNotEmpty()) { "Select at least one page to delete." }
            ensureInit(context)
            PDDocument.load(sourceFile).use { src ->
                val remaining = (0 until src.numberOfPages).filter { it !in toDelete }
                require(remaining.isNotEmpty()) { "Cannot delete all pages from the PDF." }
                PDDocument().use { dst ->
                    for (idx in remaining) {
                        dst.importPage(src.getPage(idx))
                    }
                    val base = sourceFile.nameWithoutExtension
                    val out = File(
                        defaultOutputDir(),
                        outputName ?: "${base}_deleted_${System.currentTimeMillis() % 10000}.pdf"
                    )
                    dst.save(out)
                    out
                }
            }
        }
    }

    /**
     * Stamp a diagonal semi-transparent text watermark across all pages of [sourceFile].
     * Uses PDFBox vector text + [PDExtendedGraphicsState] for printable ASCII text, and
     * renders via Android Canvas for non-ASCII (e.g. CJK) text so WinAnsiEncoding never throws.
     */
    suspend fun addTextWatermark(
        context: Context,
        sourceFile: File,
        watermarkText: String,
        opacity: Float = 0.2f,
        fontSize: Float = 44f,
        angleDegrees: Float = 45f,
        colorArgb: Int = Color.GRAY,
        outputName: String? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanText = watermarkText.trim()
            require(cleanText.isNotEmpty()) { "Enter watermark text." }
            val safeOpacity = opacity.coerceIn(0.05f, 1f)
            val safeFontSize = fontSize.coerceIn(12f, 120f)
            ensureInit(context)
            PDDocument.load(sourceFile).use { doc ->
                require(doc.numberOfPages > 0) { "PDF has no pages." }
                val isAscii = cleanText.all { it.code in 0x20..0x7E }
                if (isAscii) {
                    val font = PDType1Font.HELVETICA_BOLD
                    val gs = PDExtendedGraphicsState().apply {
                        nonStrokingAlphaConstant = safeOpacity
                        alphaSourceFlag = false
                    }
                    val r = Color.red(colorArgb) / 255f
                    val g = Color.green(colorArgb) / 255f
                    val b = Color.blue(colorArgb) / 255f
                    val rad = Math.toRadians(angleDegrees.toDouble())
                    val cosA = cos(rad).toFloat()
                    val sinA = sin(rad).toFloat()
                    for (i in 0 until doc.numberOfPages) {
                        val page = doc.getPage(i)
                        val box = page.cropBox ?: page.mediaBox
                        val textWidth = (font.getStringWidth(cleanText) / 1000f) * safeFontSize
                        val centerX = box.lowerLeftX + box.width / 2f
                        val centerY = box.lowerLeftY + box.height / 2f
                        val tx = centerX - (textWidth / 2f) * cosA + (safeFontSize / 3f) * sinA
                        val ty = centerY - (textWidth / 2f) * sinA - (safeFontSize / 3f) * cosA
                        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                            cs.saveGraphicsState()
                            cs.setGraphicsStateParameters(gs)
                            cs.setNonStrokingColor(r, g, b)
                            cs.beginText()
                            cs.setFont(font, safeFontSize)
                            cs.setTextMatrix(Matrix.getRotateInstance(rad, tx, ty))
                            cs.showText(cleanText)
                            cs.endText()
                            cs.restoreGraphicsState()
                        }
                    }
                } else {
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(
                            (safeOpacity * 255f).toInt().coerceIn(12, 255),
                            Color.red(colorArgb),
                            Color.green(colorArgb),
                            Color.blue(colorArgb)
                        )
                        textSize = 96f
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                        textAlign = Paint.Align.CENTER
                    }
                    val textW = paint.measureText(cleanText).coerceAtLeast(100f)
                    val fm = paint.fontMetrics
                    val textH = (fm.descent - fm.ascent).coerceAtLeast(60f)
                    val diag = hypot(textW.toDouble(), textH.toDouble()).toInt() + 80
                    val bmpSize = diag.coerceIn(256, 1600)
                    val overlay = Bitmap.createBitmap(bmpSize, bmpSize, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(overlay)
                    canvas.save()
                    canvas.translate(bmpSize / 2f, bmpSize / 2f)
                    canvas.rotate(-angleDegrees)
                    val baseline = -(fm.ascent + fm.descent) / 2f
                    canvas.drawText(cleanText, 0f, baseline, paint)
                    canvas.restore()

                    val pdImage = LosslessFactory.createFromImage(doc, overlay)
                    for (i in 0 until doc.numberOfPages) {
                        val page = doc.getPage(i)
                        val box = page.cropBox ?: page.mediaBox
                        val drawSize = minOf(box.width, box.height) * 0.85f
                        val dx = box.lowerLeftX + (box.width - drawSize) / 2f
                        val dy = box.lowerLeftY + (box.height - drawSize) / 2f
                        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                            cs.drawImage(pdImage, dx, dy, drawSize, drawSize)
                        }
                    }
                    overlay.recycle()
                }
                val base = sourceFile.nameWithoutExtension
                val out = File(
                    defaultOutputDir(),
                    outputName ?: "${base}_watermarked_${System.currentTimeMillis() % 10000}.pdf"
                )
                doc.save(out)
                out
            }
        }
    }

    /** Stamp normalized freehand ink strokes onto [zeroBasedPage] and save a new signed PDF copy. */
    suspend fun stampInkOnPage(
        context: Context,
        sourceFile: File,
        zeroBasedPage: Int,
        strokes: List<List<Pair<Float, Float>>>, // normalized 0..1 coordinates
        colorArgb: Int,
        strokeWidthRatio: Float = 0.008f
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(strokes.isNotEmpty()) { "Draw a signature or highlight first." }
            ensureInit(context)
            PDDocument.load(sourceFile).use { doc ->
                require(zeroBasedPage in 0 until doc.numberOfPages) { "Invalid page." }
                val page = doc.getPage(zeroBasedPage)
                val box = page.mediaBox
                val bmpW = 1000
                val bmpH = ((box.height / box.width.coerceAtLeast(1f)) * bmpW).toInt().coerceIn(400, 1800)
                val overlay = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(overlay)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = colorArgb
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    strokeWidth = (bmpW * strokeWidthRatio).coerceAtLeast(4f)
                }
                for (stroke in strokes) {
                    if (stroke.size < 2) continue
                    val path = Path()
                    path.moveTo(stroke[0].first * bmpW, stroke[0].second * bmpH)
                    for (i in 1 until stroke.size) {
                        path.lineTo(stroke[i].first * bmpW, stroke[i].second * bmpH)
                    }
                    canvas.drawPath(path, paint)
                }
                val pdImage = LosslessFactory.createFromImage(doc, overlay)
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.drawImage(pdImage, 0f, 0f, box.width, box.height)
                }
                overlay.recycle()
                val out = File(defaultOutputDir(), "${sourceFile.nameWithoutExtension}_signed_${System.currentTimeMillis() % 10000}.pdf")
                doc.save(out)
                out
            }
        }
    }
}
