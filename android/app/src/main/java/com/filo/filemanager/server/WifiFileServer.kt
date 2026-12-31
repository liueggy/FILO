package com.filo.filemanager.server

import android.content.Context
import android.os.Environment
import fi.iki.elonen.NanoHTTPD
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Lightweight LAN-only HTTP file server ("Access from PC") built on already-bundled NanoHTTPD.
 * Protected with a randomly generated 4-digit PIN and strict canonical path sandboxing.
 */
class WifiFileServer(
    port: Int = 8080,
    val pin: String = generatePin(),
    private val rootDir: File = Environment.getExternalStorageDirectory()
) : NanoHTTPD(port) {

    private val canonicalRoot: String = rootDir.canonicalPath

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri ?: "/"
        val params = session.parameters

        // Check PIN cookie or query param
        val suppliedPin = params["pin"]?.firstOrNull()
            ?: session.cookies.read("filo_pin")
        if (uri == "/login" && session.method == Method.POST) {
            val files = HashMap<String, String>()
            runCatching { session.parseBody(files) }
            val posted = session.parameters["pin"]?.firstOrNull()?.trim()
            return if (posted == pin) {
                session.cookies.set("filo_pin", pin, 1)
                val resp = newFixedLengthResponse(Response.Status.REDIRECT, MIME_HTML, "")
                resp.addHeader("Location", "/")
                resp
            } else {
                newFixedLengthResponse(Response.Status.UNAUTHORIZED, MIME_HTML, renderLoginPage(true))
            }
        }
        if (suppliedPin != pin) {
            return newFixedLengthResponse(Response.Status.UNAUTHORIZED, MIME_HTML, renderLoginPage(false))
        }
        if (params["pin"]?.firstOrNull() == pin) {
            session.cookies.set("filo_pin", pin, 1)
        }

        // Upload handler
        if (uri == "/upload" && session.method == Method.POST) {
            return handleUpload(session)
        }

        // Create folder handler
        if (uri == "/mkdir" && session.method == Method.POST) {
            val files = HashMap<String, String>()
            runCatching { session.parseBody(files) }
            val relParent = session.parameters["path"]?.firstOrNull().orEmpty()
            val folderName = session.parameters["name"]?.firstOrNull()?.trim().orEmpty()
            val parent = resolveSafe(relParent)
            if (parent != null && parent.isDirectory && isValidSingleName(folderName)) {
                val targetDir = File(parent, folderName)
                if (isWithinRoot(targetDir)) {
                    targetDir.mkdirs()
                }
            }
            val resp = newFixedLengthResponse(Response.Status.REDIRECT, MIME_HTML, "")
            resp.addHeader("Location", "/browse?path=${urlEnc(relParent)}")
            return resp
        }

        // Delete handler
        if (uri == "/delete" && session.method == Method.POST) {
            val files = HashMap<String, String>()
            runCatching { session.parseBody(files) }
            val relTarget = session.parameters["path"]?.firstOrNull().orEmpty()
            val target = resolveSafe(relTarget)
            val parentRel = relTarget.trim('/').substringBeforeLast('/', "")
            if (target != null && target.exists() && isWithinRoot(target) && target.canonicalPath != canonicalRoot) {
                target.deleteRecursively()
            }
            val resp = newFixedLengthResponse(Response.Status.REDIRECT, MIME_HTML, "")
            resp.addHeader("Location", "/browse?path=${urlEnc(parentRel)}")
            return resp
        }

        // Multi-file / folder ZIP download endpoint (GET or POST)
        if (uri == "/download-zip" && (session.method == Method.POST || session.method == Method.GET)) {
            return handleDownloadZip(session)
        }

        // Download / inline preview file
        if (uri == "/download") {
            val relPath = params["path"]?.firstOrNull().orEmpty()
            val target = resolveSafe(relPath)
                ?: return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Forbidden")
            if (!target.exists() || !target.isFile || !isWithinRoot(target)) {
                return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "File not found")
            }
            val isInline = params["inline"]?.firstOrNull() == "1" || params["preview"]?.firstOrNull() == "1"
            val ext = target.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val mime = if (isInline && ext in TEXT_EXTENSIONS) {
                "text/plain; charset=utf-8"
            } else {
                guessMime(target.name)
            }
            val disposition = if (isInline && ext !in UNSAFE_INLINE_EXTENSIONS) "inline" else "attachment"
            val resp = newFixedLengthResponse(Response.Status.OK, mime, FileInputStream(target), target.length())
            resp.addHeader("Content-Disposition", "$disposition; filename=\"${sanitizeHeaderFilename(target.name)}\"")
            resp.addHeader("X-Content-Type-Options", "nosniff")
            return resp
        }

        // Browse directory (default)
        val relPath = params["path"]?.firstOrNull().orEmpty()
        val dir = resolveSafe(relPath)
            ?: return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Forbidden")
        if (!dir.exists() || !dir.isDirectory || !isWithinRoot(dir)) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Folder not found")
        }
        return newFixedLengthResponse(Response.Status.OK, MIME_HTML, renderDirectoryHtml(dir, relPath))
    }

    private fun handleUpload(session: IHTTPSession): Response {
        val tempFiles = HashMap<String, String>()
        val isAjax = session.parameters["ajax"]?.firstOrNull() == "1" ||
            session.headers["accept"]?.contains("application/json", ignoreCase = true) == true
        try {
            session.parseBody(tempFiles)
        } catch (e: Exception) {
            return if (isAjax) {
                newFixedLengthResponse(
                    Response.Status.INTERNAL_ERROR,
                    "application/json; charset=utf-8",
                    """{"ok":false,"error":"${escapeJson(e.message ?: "Upload error")}"}"""
                )
            } else {
                newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Upload error: ${e.message}")
            }
        }
        val relDir = session.parameters["path"]?.firstOrNull().orEmpty()
        val destDir = resolveSafe(relDir) ?: return if (isAjax) {
            newFixedLengthResponse(Response.Status.FORBIDDEN, "application/json; charset=utf-8", """{"ok":false,"error":"Forbidden"}""")
        } else {
            newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Forbidden")
        }

        val rawName = session.parameters["file"]?.firstOrNull()
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.replace('\u0000', '_')
            ?.replace("..", "_")
            ?.trim()
        val uploadedName = if (rawName.isNullOrEmpty() || rawName == "." || rawName == "..") {
            "upload_${System.currentTimeMillis()}"
        } else {
            rawName
        }

        val tmpPath = tempFiles["file"]
        if (tmpPath != null && destDir.isDirectory) {
            val outFile = File(destDir, uploadedName)
            if (!isWithinRoot(outFile)) {
                return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Forbidden")
            }
            try {
                File(tmpPath).inputStream().use { input ->
                    FileOutputStream(outFile).use { output -> input.copyTo(output, 64 * 1024) }
                }
            } catch (e: Exception) {
                return if (isAjax) {
                    newFixedLengthResponse(
                        Response.Status.INTERNAL_ERROR,
                        "application/json; charset=utf-8",
                        """{"ok":false,"error":"${escapeJson(e.message ?: "Write error")}"}"""
                    )
                } else {
                    newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Upload write error: ${e.message}")
                }
            }
        }
        return if (isAjax) {
            newFixedLengthResponse(
                Response.Status.OK,
                "application/json; charset=utf-8",
                """{"ok":true,"name":"${escapeJson(uploadedName)}"}"""
            )
        } else {
            val resp = newFixedLengthResponse(Response.Status.REDIRECT, MIME_HTML, "")
            resp.addHeader("Location", "/browse?path=${urlEnc(relDir)}")
            resp
        }
    }

    private fun handleDownloadZip(session: IHTTPSession): Response {
        if (session.method == Method.POST) {
            val files = HashMap<String, String>()
            runCatching { session.parseBody(files) }
        }
        val params = session.parameters
        val rawPaths = LinkedHashSet<String>()
        params["path"]?.forEach { p ->
            val trimmed = p.trim()
            if (trimmed.isNotEmpty()) rawPaths.add(trimmed)
        }
        params["paths"]?.forEach { csv ->
            csv.split(',').forEach { part ->
                val trimmed = part.trim()
                if (trimmed.isNotEmpty()) rawPaths.add(trimmed)
            }
        }

        if (rawPaths.isEmpty()) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "No files selected")
        }

        val resolvedTargets = ArrayList<File>()
        for (rel in rawPaths) {
            val target = resolveSafe(rel)
                ?: return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Forbidden")
            if (!isWithinRoot(target)) {
                return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Forbidden")
            }
            if (target.exists()) {
                resolvedTargets.add(target)
            }
        }

        if (resolvedTargets.isEmpty()) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "No matching files found")
        }

        val pipedIn = PipedInputStream(64 * 1024)
        val pipedOut = PipedOutputStream(pipedIn)

        Thread({
            val addedEntries = HashSet<String>()
            try {
                ZipOutputStream(BufferedOutputStream(pipedOut, 64 * 1024)).use { zos ->
                    for (target in resolvedTargets) {
                        val baseEntryName = if (target.canonicalPath == canonicalRoot) {
                            "files"
                        } else {
                            target.name
                        }
                        addFileToZip(zos, target, baseEntryName, addedEntries)
                    }
                    zos.finish()
                }
            } catch (_: IOException) {
                // Client disconnected or stream closed early
            } catch (_: Exception) {
                // Ensure pipe closes so reader does not hang
            } finally {
                runCatching { pipedOut.close() }
            }
        }, "filo-zip-stream").apply {
            isDaemon = true
            start()
        }

        val zipName = if (resolvedTargets.size == 1 && resolvedTargets[0].canonicalPath != canonicalRoot) {
            "${sanitizeHeaderFilename(resolvedTargets[0].name)}.zip"
        } else {
            "filo_files.zip"
        }

        val resp = newChunkedResponse(Response.Status.OK, "application/zip", pipedIn)
        resp.addHeader("Content-Disposition", "attachment; filename=\"$zipName\"")
        resp.addHeader("X-Content-Type-Options", "nosniff")
        resp.addHeader("Cache-Control", "no-store")
        return resp
    }

    private fun addFileToZip(
        zos: ZipOutputStream,
        file: File,
        entryName: String,
        addedEntries: MutableSet<String>
    ) {
        if (!isWithinRoot(file) || !file.exists()) return
        val normalized = entryName.trimStart('/').replace('\\', '/')
        if (normalized.isEmpty()) return

        if (file.isDirectory) {
            val dirEntry = if (normalized.endsWith('/')) normalized else "$normalized/"
            val children = file.listFiles().orEmpty()
                .filter { !it.name.startsWith(".filo_") && isWithinRoot(it) }
            if (children.isEmpty()) {
                if (addedEntries.add(dirEntry)) {
                    zos.putNextEntry(ZipEntry(dirEntry))
                    zos.closeEntry()
                }
            } else {
                for (child in children) {
                    addFileToZip(zos, child, "$dirEntry${child.name}", addedEntries)
                }
            }
        } else if (file.isFile) {
            val uniqueEntry = makeUniqueEntryName(normalized, addedEntries)
            zos.putNextEntry(ZipEntry(uniqueEntry))
            FileInputStream(file).use { input ->
                input.copyTo(zos, 64 * 1024)
            }
            zos.closeEntry()
        }
    }

    private fun makeUniqueEntryName(entry: String, addedEntries: MutableSet<String>): String {
        if (addedEntries.add(entry)) return entry
        val dot = entry.lastIndexOf('.')
        val slash = entry.lastIndexOf('/')
        val base: String
        val ext: String
        if (dot > slash) {
            base = entry.substring(0, dot)
            ext = entry.substring(dot)
        } else {
            base = entry
            ext = ""
        }
        var index = 1
        while (true) {
            val candidate = "${base}_$index$ext"
            if (addedEntries.add(candidate)) return candidate
            index++
        }
    }

    private fun resolveSafe(relPath: String): File? {
        if (relPath.contains('\u0000')) return null
        val cleaned = relPath.trimStart('/', '\\')
        val candidate = if (cleaned.isEmpty()) rootDir else File(rootDir, cleaned)
        val canonical = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
        return if (canonical == canonicalRoot || canonical.startsWith(canonicalRoot + File.separator)) candidate else null
    }

    private fun isWithinRoot(file: File): Boolean {
        val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return false
        return canonical == canonicalRoot || canonical.startsWith(canonicalRoot + File.separator)
    }

    private fun isValidSingleName(name: String): Boolean {
        return name.isNotEmpty() &&
            name != "." &&
            name != ".." &&
            !name.contains('/') &&
            !name.contains('\\') &&
            !name.contains("..") &&
            !name.contains('\u0000')
    }

    private fun renderLoginPage(hasError: Boolean): String = """
        <!DOCTYPE html><html><head><meta charset="utf-8"/><meta name="viewport" content="width=device-width,initial-scale=1"/>
        <title>FILO Wi-Fi Access</title>
        <style>
          :root{--bg:#0d1117;--card:#161b22;--border:#30363d;--text:#e6edf3;--muted:#8b949e;--accent:#4f8cff;--accent-hover:#3b7bf2;--danger:#fb7185}
          *{box-sizing:border-box}
          body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:radial-gradient(circle at top,#162033 0%,var(--bg) 60%);color:var(--text);font-family:system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;padding:16px}
          .card{background:var(--card);border:1px solid var(--border);border-radius:18px;padding:32px 28px;width:min(360px,100%);text-align:center;box-shadow:0 20px 50px rgba(0,0,0,.45)}
          .logo{display:inline-flex;align-items:center;justify-content:center;width:48px;height:48px;border-radius:14px;background:rgba(79,140,255,.15);color:var(--accent);font-size:22px;margin-bottom:12px}
          h2{margin:0 0 6px;font-size:20px;font-weight:700}
          .sub{color:var(--muted);font-size:13px;margin:0 0 18px}
          input{width:100%;padding:13px;border-radius:10px;border:1px solid var(--border);background:var(--bg);color:#fff;font-size:22px;text-align:center;letter-spacing:8px;margin-bottom:14px;outline:none;transition:border-color .15s}
          input:focus{border-color:var(--accent)}
          button{width:100%;padding:12px;border:0;border-radius:10px;background:var(--accent);color:#fff;font-weight:600;font-size:15px;cursor:pointer;transition:background .15s}
          button:hover{background:var(--accent-hover)}
          .err{color:var(--danger);font-size:13px;margin:-6px 0 12px}
        </style></head><body><div class="card">
        <div class="logo">📁</div>
        <h2 data-i18n="title">FILO Wi-Fi Access</h2>
        <p class="sub" data-i18n="subtitle">Enter the 4-digit PIN shown on your phone</p>
        ${if (hasError) "<p class='err' data-i18n='err'>Incorrect PIN</p>" else ""}
        <form method="POST" action="/login">
          <input name="pin" type="password" inputmode="numeric" maxlength="8" autofocus placeholder="••••" autocomplete="one-time-code"/>
          <button type="submit" data-i18n="unlock">Unlock</button>
        </form>
        </div>
        <script>
        (function(){
          var isZh=(navigator.language||'').toLowerCase().indexOf('zh')===0;
          var d=isZh?{
            title:'FILO Wi-Fi 文件访问',
            subtitle:'请输入手机上显示的 4 位 PIN 码',
            err:'PIN 码不正确',
            unlock:'解锁访问'
          }:{
            title:'FILO Wi-Fi Access',
            subtitle:'Enter the 4-digit PIN shown on your phone',
            err:'Incorrect PIN',
            unlock:'Unlock'
          };
          var els=document.querySelectorAll('[data-i18n]');
          for(var i=0;i<els.length;i++){var k=els[i].getAttribute('data-i18n');if(d[k])els[i].textContent=d[k];}
        })();
        </script></body></html>
    """.trimIndent()

    private fun renderDirectoryHtml(dir: File, relPath: String): String {
        val cleanRel = relPath.trim('/')
        val children = dir.listFiles().orEmpty()
            .filter { !it.name.startsWith(".filo_") }
            .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase(Locale.ROOT) }))
        val parentRel = cleanRel.substringBeforeLast('/', "")
        val showUp = cleanRel.isNotEmpty()

        val breadcrumbs = StringBuilder()
        breadcrumbs.append("<a href='/browse?path=' class='crumb' data-i18n='root'>Root</a>")
        if (cleanRel.isNotEmpty()) {
            var acc = ""
            for (segment in cleanRel.split('/').filter { it.isNotEmpty() }) {
                acc = if (acc.isEmpty()) segment else "$acc/$segment"
                breadcrumbs.append("<span class='sep'>/</span><a href='/browse?path=${urlEnc(acc)}' class='crumb'>${escapeHtml(segment)}</a>")
            }
        }

        val rows = StringBuilder()
        if (showUp) {
            rows.append(
                "<tr class='row-up'><td></td><td colspan='3'><a class='name-link' href='/browse?path=${urlEnc(parentRel)}'>⬆ <span data-i18n='parent'>Parent folder</span></a></td></tr>"
            )
        }
        if (children.isEmpty()) {
            rows.append("<tr class='empty-row'><td colspan='4' data-i18n='empty'>This folder is empty</td></tr>")
        }
        for (f in children) {
            val childRel = if (cleanRel.isEmpty()) f.name else "$cleanRel/${f.name}"
            val safeName = escapeHtml(f.name)
            val safeRelAttr = escapeHtml(childRel)
            val encodedRel = urlEnc(childRel)
            if (f.isDirectory) {
                rows.append(
                    """
                    <tr>
                      <td class="col-chk"><input type="checkbox" class="item-chk" value="$safeRelAttr" aria-label="$safeName"/></td>
                      <td class="col-name"><a class="name-link" href="/browse?path=$encodedRel"><span class="ico">📁</span><span class="fname">$safeName</span></a></td>
                      <td class="col-size" data-i18n="folder">Folder</td>
                      <td class="col-act">
                        <form class="inline-form del-form" method="POST" action="/delete" data-name="$safeName">
                          <input type="hidden" name="path" value="$safeRelAttr"/>
                          <button class="btn btn-sm btn-danger" type="submit" data-i18n="del">Delete</button>
                        </form>
                      </td>
                    </tr>
                    """.trimIndent()
                )
            } else {
                val previewType = getPreviewType(f.name)
                val sizeBytes = f.length()
                val icon = when (previewType) {
                    "image" -> "🖼️"
                    "video" -> "🎬"
                    "audio" -> "🎵"
                    "text" -> "📝"
                    else -> "📄"
                }
                val nameCell = if (previewType != "none") {
                    """<a class="name-link preview-trigger" href="/download?path=$encodedRel" data-path="$encodedRel" data-name="$safeName" data-type="$previewType" data-size="$sizeBytes"><span class="ico">$icon</span><span class="fname">$safeName</span></a>"""
                } else {
                    """<a class="name-link" href="/download?path=$encodedRel"><span class="ico">$icon</span><span class="fname">$safeName</span></a>"""
                }
                val previewBtn = if (previewType != "none") {
                    """<button class="btn btn-sm btn-ghost preview-trigger" type="button" data-path="$encodedRel" data-name="$safeName" data-type="$previewType" data-size="$sizeBytes" data-i18n="preview">Preview</button>"""
                } else {
                    ""
                }
                rows.append(
                    """
                    <tr>
                      <td class="col-chk"><input type="checkbox" class="item-chk" value="$safeRelAttr" aria-label="$safeName"/></td>
                      <td class="col-name">$nameCell</td>
                      <td class="col-size">${humanSize(sizeBytes)}</td>
                      <td class="col-act">
                        $previewBtn
                        <a class="btn btn-sm btn-ghost" href="/download?path=$encodedRel" data-i18n="download">Download</a>
                        <form class="inline-form del-form" method="POST" action="/delete" data-name="$safeName">
                          <input type="hidden" name="path" value="$safeRelAttr"/>
                          <button class="btn btn-sm btn-danger" type="submit" data-i18n="del">Delete</button>
                        </form>
                      </td>
                    </tr>
                    """.trimIndent()
                )
            }
        }

        val currentRelAttr = escapeHtml(cleanRel)
        val currentRelUrl = urlEnc(cleanRel)

        return """
            <!DOCTYPE html><html><head><meta charset="utf-8"/><meta name="viewport" content="width=device-width,initial-scale=1"/>
            <title>FILO — /${escapeHtml(cleanRel)}</title>
            <style>
              :root{
                --bg:#0d1117;--surface:#161b22;--surface-2:#1c2330;--border:#30363d;
                --text:#e6edf3;--muted:#8b949e;--accent:#4f8cff;--accent-hover:#3b7bf2;
                --danger:#e11d48;--danger-hover:#be123c;--ok:#22c55e;
              }
              *{box-sizing:border-box}
              body{margin:0;background:var(--bg);color:var(--text);font-family:system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;padding:16px;min-height:100vh}
              .wrap{max-width:1060px;margin:0 auto}
              .header{display:flex;flex-wrap:wrap;gap:12px;align-items:center;justify-content:space-between;background:var(--surface);border:1px solid var(--border);border-radius:14px;padding:14px 18px;margin-bottom:12px}
              .brand{display:flex;align-items:center;gap:10px;min-width:0}
              .brand-badge{background:rgba(79,140,255,.16);color:var(--accent);font-weight:700;padding:4px 9px;border-radius:8px;font-size:13px;letter-spacing:.4px}
              .breadcrumbs{display:flex;flex-wrap:wrap;align-items:center;gap:4px;font-size:14px;min-width:0;word-break:break-all}
              .crumb{color:#93c5fd;text-decoration:none}
              .crumb:hover{text-decoration:underline}
              .sep{color:var(--muted)}
              .header-right{display:flex;align-items:center;gap:8px;flex-wrap:wrap}

              .dropzone{background:var(--surface);border:2px dashed var(--border);border-radius:14px;padding:18px;text-align:center;margin-bottom:12px;transition:border-color .15s,background .15s;cursor:pointer}
              .dropzone.dragover{border-color:var(--accent);background:rgba(79,140,255,.08)}
              .dropzone p{margin:4px 0;font-size:14px;color:var(--muted)}
              .dropzone strong{color:var(--text)}
              .progress-wrap{display:none;margin-top:12px;text-align:left}
              .progress-wrap.active{display:block}
              .progress-bar-bg{height:8px;background:var(--bg);border-radius:999px;overflow:hidden;border:1px solid var(--border)}
              .progress-bar-fill{height:100%;width:0%;background:linear-gradient(90deg,var(--accent),#7aa7ff);transition:width .1s}
              .progress-text{font-size:12px;color:var(--muted);margin-top:6px;display:flex;justify-content:space-between}

              .toolbar{display:flex;flex-wrap:wrap;gap:10px;align-items:center;justify-content:space-between;background:var(--surface);border:1px solid var(--border);border-radius:14px;padding:10px 14px;margin-bottom:12px}
              .toolbar-left,.toolbar-right{display:flex;flex-wrap:wrap;gap:8px;align-items:center}
              .inline-form{display:inline-flex;gap:6px;align-items:center;margin:0}

              input[type=text]{background:var(--bg);color:var(--text);border:1px solid var(--border);border-radius:8px;padding:7px 10px;font-size:13px;outline:none}
              input[type=text]:focus{border-color:var(--accent)}
              input[type=checkbox]{width:16px;height:16px;accent-color:var(--accent);cursor:pointer}

              .btn{display:inline-flex;align-items:center;justify-content:center;gap:6px;background:var(--accent);color:#fff;border:1px solid transparent;border-radius:8px;padding:7px 12px;cursor:pointer;font-size:13px;font-weight:500;text-decoration:none;transition:background .15s,opacity .15s;white-space:nowrap}
              .btn:hover{background:var(--accent-hover)}
              .btn:disabled{opacity:.45;cursor:not-allowed}
              .btn-sm{padding:5px 9px;font-size:12px;border-radius:7px}
              .btn-ghost{background:var(--surface-2);border-color:var(--border);color:var(--text)}
              .btn-ghost:hover{background:#262f40}
              .btn-danger{background:var(--danger)}
              .btn-danger:hover{background:var(--danger-hover)}

              .table-wrap{background:var(--surface);border:1px solid var(--border);border-radius:14px;overflow-x:auto}
              table{width:100%;border-collapse:collapse;min-width:520px}
              th,td{padding:11px 12px;border-bottom:1px solid #21262d;text-align:left;font-size:14px;vertical-align:middle}
              th{background:#121720;color:var(--muted);font-weight:600;font-size:12px;text-transform:uppercase;letter-spacing:.4px}
              tr:last-child td{border-bottom:none}
              tbody tr:hover{background:rgba(255,255,255,.025)}
              .col-chk{width:40px;text-align:center}
              .col-size{width:105px;color:var(--muted);white-space:nowrap;font-variant-numeric:tabular-nums}
              .col-act{width:230px;text-align:right;white-space:nowrap}
              .col-act .btn,.col-act form{margin-left:4px}
              .name-link{display:inline-flex;align-items:center;gap:8px;color:var(--text);text-decoration:none;word-break:break-word}
              .name-link:hover .fname{color:#93c5fd;text-decoration:underline}
              .ico{font-size:16px;flex-shrink:0}
              .empty-row td{text-align:center;color:var(--muted);padding:28px}

              .modal{display:none;position:fixed;inset:0;z-index:1000;background:rgba(0,0,0,.78);align-items:center;justify-content:center;padding:16px}
              .modal.open{display:flex}
              .modal-card{background:var(--surface);border:1px solid var(--border);border-radius:16px;width:min(920px,100%);max-height:92vh;display:flex;flex-direction:column;overflow:hidden;box-shadow:0 24px 60px rgba(0,0,0,.6)}
              .modal-head{display:flex;align-items:center;justify-content:space-between;gap:12px;padding:12px 16px;border-bottom:1px solid var(--border)}
              .modal-title{font-weight:600;font-size:14px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
              .modal-actions{display:flex;align-items:center;gap:8px;flex-shrink:0}
              .modal-body{padding:16px;overflow:auto;display:flex;align-items:center;justify-content:center;min-height:180px;background:#090c10}
              .modal-body img{max-width:100%;max-height:72vh;border-radius:8px;object-fit:contain}
              .modal-body video{max-width:100%;max-height:72vh;border-radius:8px;background:#000}
              .modal-body audio{width:min(520px,100%)}
              .modal-body pre{margin:0;width:100%;max-height:70vh;overflow:auto;background:var(--bg);border:1px solid var(--border);border-radius:8px;padding:14px;color:var(--text);font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;font-size:13px;line-height:1.5;white-space:pre-wrap;word-break:break-word}
              .modal-msg{color:var(--muted);font-size:14px;text-align:center;padding:24px}

              @media (max-width:640px){
                body{padding:10px}
                .header,.toolbar{padding:10px 12px}
                .col-act{width:auto}
              }
            </style></head><body><div class="wrap">
            <div class="header">
              <div class="brand">
                <span class="brand-badge">FILO</span>
                <div class="breadcrumbs">$breadcrumbs</div>
              </div>
              <div class="header-right">
                <button type="button" class="btn btn-sm btn-ghost" id="langToggle">中文</button>
              </div>
            </div>

            <div class="dropzone" id="dropzone">
              <input type="file" id="fileInput" multiple style="display:none"/>
              <p><strong data-i18n="dropTitle">Drag &amp; drop files here</strong> · <span data-i18n="dropSub">or click to choose files</span></p>
              <div class="progress-wrap" id="progressWrap">
                <div class="progress-bar-bg"><div class="progress-bar-fill" id="progressFill"></div></div>
                <div class="progress-text"><span id="progressLabel"></span><span id="progressPct">0%</span></div>
              </div>
            </div>

            <div class="toolbar">
              <div class="toolbar-left">
                <button type="button" class="btn" id="zipBtn" disabled>
                  <span>📦</span><span id="zipBtnText" data-i18n="dlZip">Download ZIP</span>
                </button>
                <span id="selCount" style="font-size:12px;color:var(--muted)"></span>
              </div>
              <div class="toolbar-right">
                <form class="inline-form" method="POST" action="/mkdir">
                  <input type="hidden" name="path" value="$currentRelAttr"/>
                  <input type="text" name="name" id="mkdirInput" placeholder="New folder" required/>
                  <button class="btn btn-ghost" type="submit" data-i18n="createFolder">Create</button>
                </form>
              </div>
            </div>

            <div class="table-wrap">
              <table>
                <thead>
                  <tr>
                    <th class="col-chk"><input type="checkbox" id="selectAll" aria-label="Select all"/></th>
                    <th data-i18n="colName">Name</th>
                    <th class="col-size" data-i18n="colSize">Size</th>
                    <th class="col-act" data-i18n="colAct">Action</th>
                  </tr>
                </thead>
                <tbody>$rows</tbody>
              </table>
            </div>

            <form id="zipForm" method="POST" action="/download-zip" style="display:none"></form>

            <div class="modal" id="previewModal" role="dialog" aria-modal="true">
              <div class="modal-card">
                <div class="modal-head">
                  <div class="modal-title" id="modalTitle"></div>
                  <div class="modal-actions">
                    <a class="btn btn-sm btn-ghost" id="modalDownload" href="#" data-i18n="download">Download</a>
                    <button type="button" class="btn btn-sm btn-danger" id="modalClose" data-i18n="close">Close</button>
                  </div>
                </div>
                <div class="modal-body" id="modalBody"></div>
              </div>
            </div>

            </div>
            <script>
            (function(){
              var MAX_TEXT_PREVIEW = 512 * 1024;
              var currentPath = "$currentRelUrl";
              var dict = {
                en: {
                  root:'Root', parent:'Parent folder', empty:'This folder is empty', folder:'Folder',
                  dropTitle:'Drag & drop files here', dropSub:'or click to choose files',
                  dlZip:'Download ZIP', createFolder:'Create', newFolderPh:'New folder',
                  colName:'Name', colSize:'Size', colAct:'Action',
                  preview:'Preview', download:'Download', del:'Delete', close:'Close',
                  selected:'selected', uploading:'Uploading', uploadDone:'Upload complete!',
                  uploadFail:'Upload failed', loading:'Loading preview...',
                  tooLarge:'File is too large for inline text preview. Please download it instead.',
                  confirmDel:'Delete this item?', langBtn:'中文'
                },
                zh: {
                  root:'根目录', parent:'返回上级目录', empty:'此文件夹为空', folder:'文件夹',
                  dropTitle:'拖拽文件到此处上传', dropSub:'或点击选择文件（支持多选）',
                  dlZip:'打包下载 ZIP', createFolder:'新建', newFolderPh:'新建文件夹名称',
                  colName:'名称', colSize:'大小', colAct:'操作',
                  preview:'预览', download:'下载', del:'删除', close:'关闭',
                  selected:'项已选', uploading:'正在上传', uploadDone:'上传完成！',
                  uploadFail:'上传失败', loading:'正在加载预览...',
                  tooLarge:'文本文件过大，无法在线预览，请直接下载查看。',
                  confirmDel:'确定要删除此项吗？', langBtn:'EN'
                }
              };

              var savedLang = null;
              try { savedLang = localStorage.getItem('filo_lang'); } catch(e){}
              var lang = (savedLang === 'zh' || savedLang === 'en')
                ? savedLang
                : ((navigator.language || '').toLowerCase().indexOf('zh') === 0 ? 'zh' : 'en');

              function t(key){ return (dict[lang] && dict[lang][key]) || dict.en[key] || key; }

              function applyLang(){
                var els = document.querySelectorAll('[data-i18n]');
                for (var i = 0; i < els.length; i++){
                  var k = els[i].getAttribute('data-i18n');
                  if (dict[lang][k]) els[i].textContent = dict[lang][k];
                }
                var mkdirInput = document.getElementById('mkdirInput');
                if (mkdirInput) mkdirInput.placeholder = t('newFolderPh');
                var toggle = document.getElementById('langToggle');
                if (toggle) toggle.textContent = t('langBtn');
                updateSelectionUi();
              }

              document.getElementById('langToggle').addEventListener('click', function(){
                lang = lang === 'zh' ? 'en' : 'zh';
                try { localStorage.setItem('filo_lang', lang); } catch(e){}
                applyLang();
              });

              // Delete confirmation
              var delForms = document.querySelectorAll('.del-form');
              for (var d = 0; d < delForms.length; d++){
                delForms[d].addEventListener('submit', function(ev){
                  var name = this.getAttribute('data-name') || '';
                  if (!window.confirm(t('confirmDel') + '\n' + name)) {
                    ev.preventDefault();
                  }
                });
              }

              // Multi-select & ZIP download
              var selectAll = document.getElementById('selectAll');
              var zipBtn = document.getElementById('zipBtn');
              var zipBtnText = document.getElementById('zipBtnText');
              var selCount = document.getElementById('selCount');
              var zipForm = document.getElementById('zipForm');

              function getCheckboxes(){
                return Array.prototype.slice.call(document.querySelectorAll('.item-chk'));
              }

              function updateSelectionUi(){
                var boxes = getCheckboxes();
                var checked = boxes.filter(function(b){ return b.checked; });
                zipBtn.disabled = checked.length === 0;
                zipBtnText.textContent = checked.length > 0 ? (t('dlZip') + ' (' + checked.length + ')') : t('dlZip');
                selCount.textContent = checked.length > 0 ? (checked.length + ' ' + t('selected')) : '';
                if (selectAll) {
                  selectAll.checked = boxes.length > 0 && checked.length === boxes.length;
                  selectAll.indeterminate = checked.length > 0 && checked.length < boxes.length;
                }
              }

              if (selectAll) {
                selectAll.addEventListener('change', function(){
                  var boxes = getCheckboxes();
                  for (var i = 0; i < boxes.length; i++) boxes[i].checked = selectAll.checked;
                  updateSelectionUi();
                });
              }

              var itemBoxes = getCheckboxes();
              for (var j = 0; j < itemBoxes.length; j++){
                itemBoxes[j].addEventListener('change', updateSelectionUi);
              }

              zipBtn.addEventListener('click', function(){
                var checked = getCheckboxes().filter(function(b){ return b.checked; });
                if (checked.length === 0) return;
                zipForm.innerHTML = '';
                for (var i = 0; i < checked.length; i++){
                  var inp = document.createElement('input');
                  inp.type = 'hidden';
                  inp.name = 'path';
                  inp.value = checked[i].value;
                  zipForm.appendChild(inp);
                }
                zipForm.submit();
              });

              // Drag-and-drop & XHR upload with progress bar
              var dropzone = document.getElementById('dropzone');
              var fileInput = document.getElementById('fileInput');
              var progressWrap = document.getElementById('progressWrap');
              var progressFill = document.getElementById('progressFill');
              var progressLabel = document.getElementById('progressLabel');
              var progressPct = document.getElementById('progressPct');
              var uploading = false;

              dropzone.addEventListener('click', function(){
                if (!uploading) fileInput.click();
              });
              fileInput.addEventListener('change', function(){
                if (fileInput.files && fileInput.files.length > 0) uploadFiles(fileInput.files);
              });

              ['dragenter','dragover'].forEach(function(evt){
                dropzone.addEventListener(evt, function(e){
                  e.preventDefault();
                  e.stopPropagation();
                  dropzone.classList.add('dragover');
                });
              });
              ['dragleave','drop'].forEach(function(evt){
                dropzone.addEventListener(evt, function(e){
                  e.preventDefault();
                  e.stopPropagation();
                  dropzone.classList.remove('dragover');
                });
              });
              dropzone.addEventListener('drop', function(e){
                if (uploading) return;
                if (e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files.length > 0) {
                  uploadFiles(e.dataTransfer.files);
                }
              });

              function uploadFiles(fileList){
                var files = Array.prototype.slice.call(fileList);
                if (files.length === 0) return;
                uploading = true;
                progressWrap.classList.add('active');
                var totalBytes = files.reduce(function(sum, f){ return sum + (f.size || 0); }, 0);
                var uploadedBytes = 0;

                function next(idx){
                  if (idx >= files.length){
                    progressFill.style.width = '100%';
                    progressPct.textContent = '100%';
                    progressLabel.textContent = t('uploadDone');
                    uploading = false;
                    setTimeout(function(){ window.location.reload(); }, 350);
                    return;
                  }
                  var f = files[idx];
                  var fd = new FormData();
                  fd.append('file', f, f.name);
                  var xhr = new XMLHttpRequest();
                  xhr.open('POST', '/upload?path=' + currentPath + '&ajax=1', true);
                  xhr.setRequestHeader('Accept', 'application/json');
                  progressLabel.textContent = t('uploading') + ' (' + (idx + 1) + '/' + files.length + '): ' + f.name;
                  xhr.upload.onprogress = function(ev){
                    if (ev.lengthComputable && totalBytes > 0){
                      var pct = Math.min(99, Math.round(((uploadedBytes + ev.loaded) / totalBytes) * 100));
                      progressFill.style.width = pct + '%';
                      progressPct.textContent = pct + '%';
                    } else if (ev.lengthComputable && ev.total > 0){
                      var pct2 = Math.min(99, Math.round((ev.loaded / ev.total) * 100));
                      progressFill.style.width = pct2 + '%';
                      progressPct.textContent = pct2 + '%';
                    }
                  };
                  xhr.onload = function(){
                    if (xhr.status >= 200 && xhr.status < 300){
                      uploadedBytes += (f.size || 0);
                      next(idx + 1);
                    } else {
                      uploading = false;
                      progressLabel.textContent = t('uploadFail') + ': ' + f.name;
                    }
                  };
                  xhr.onerror = function(){
                    uploading = false;
                    progressLabel.textContent = t('uploadFail') + ': ' + f.name;
                  };
                  xhr.send(fd);
                }
                next(0);
              }

              // Inline preview modal
              var modal = document.getElementById('previewModal');
              var modalTitle = document.getElementById('modalTitle');
              var modalBody = document.getElementById('modalBody');
              var modalDownload = document.getElementById('modalDownload');
              var modalClose = document.getElementById('modalClose');

              function closeModal(){
                modal.classList.remove('open');
                modalBody.innerHTML = '';
              }

              function openPreview(encodedPath, name, type, sizeBytes){
                var dlUrl = '/download?path=' + encodedPath;
                var inlineUrl = dlUrl + '&inline=1';
                modalTitle.textContent = name;
                modalDownload.href = dlUrl;
                modalBody.innerHTML = '';

                if (type === 'image'){
                  var img = document.createElement('img');
                  img.src = inlineUrl;
                  img.alt = name;
                  modalBody.appendChild(img);
                } else if (type === 'video'){
                  var vid = document.createElement('video');
                  vid.controls = true;
                  vid.autoplay = true;
                  vid.src = inlineUrl;
                  modalBody.appendChild(vid);
                } else if (type === 'audio'){
                  var aud = document.createElement('audio');
                  aud.controls = true;
                  aud.autoplay = true;
                  aud.src = inlineUrl;
                  modalBody.appendChild(aud);
                } else if (type === 'text'){
                  if (sizeBytes > MAX_TEXT_PREVIEW){
                    var msg = document.createElement('div');
                    msg.className = 'modal-msg';
                    msg.textContent = t('tooLarge');
                    modalBody.appendChild(msg);
                  } else {
                    var loading = document.createElement('div');
                    loading.className = 'modal-msg';
                    loading.textContent = t('loading');
                    modalBody.appendChild(loading);
                    fetch(inlineUrl).then(function(r){
                      if (!r.ok) throw new Error('HTTP ' + r.status);
                      return r.text();
                    }).then(function(txt){
                      modalBody.innerHTML = '';
                      var pre = document.createElement('pre');
                      var code = document.createElement('code');
                      code.textContent = txt;
                      pre.appendChild(code);
                      modalBody.appendChild(pre);
                    }).catch(function(err){
                      modalBody.innerHTML = '';
                      var fail = document.createElement('div');
                      fail.className = 'modal-msg';
                      fail.textContent = err.message || 'Preview error';
                      modalBody.appendChild(fail);
                    });
                  }
                }
                modal.classList.add('open');
              }

              var triggers = document.querySelectorAll('.preview-trigger');
              for (var k = 0; k < triggers.length; k++){
                triggers[k].addEventListener('click', function(ev){
                  ev.preventDefault();
                  var p = this.getAttribute('data-path') || '';
                  var n = this.getAttribute('data-name') || '';
                  var tp = this.getAttribute('data-type') || 'none';
                  var sz = parseInt(this.getAttribute('data-size') || '0', 10) || 0;
                  openPreview(p, n, tp, sz);
                });
              }

              modalClose.addEventListener('click', closeModal);
              modal.addEventListener('click', function(ev){
                if (ev.target === modal) closeModal();
              });
              document.addEventListener('keydown', function(ev){
                if (ev.key === 'Escape' && modal.classList.contains('open')) closeModal();
              });

              applyLang();
            })();
            </script></body></html>
        """.trimIndent()
    }

    private fun getPreviewType(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            ext in IMAGE_EXTENSIONS -> "image"
            ext in VIDEO_EXTENSIONS -> "video"
            ext in AUDIO_EXTENSIONS -> "audio"
            ext in TEXT_EXTENSIONS -> "text"
            else -> "none"
        }
    }

    private fun urlEnc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun escapeHtml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    private fun escapeJson(s: String): String = buildString(s.length) {
        for (c in s) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(c)
            }
        }
    }

    private fun sanitizeHeaderFilename(name: String): String = name
        .replace("\"", "_")
        .replace("\r", "_")
        .replace("\n", "_")

    private fun humanSize(b: Long): String = when {
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", b / 1024.0)
        b < 1024 * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0))
        else -> String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
    }

    private fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "pdf" -> "application/pdf"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "bmp" -> "image/bmp"
        "svg" -> "image/svg+xml"
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "mkv" -> "video/x-matroska"
        "avi" -> "video/x-msvideo"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "ogg" -> "audio/ogg"
        "m4a" -> "audio/mp4"
        "flac" -> "audio/flac"
        "aac" -> "audio/aac"
        "zip" -> "application/zip"
        "txt", "md", "json", "csv", "log", "xml", "yml", "yaml", "ini", "conf",
        "kt", "java", "py", "js", "css", "sh", "gradle", "properties" -> "text/plain; charset=utf-8"
        else -> "application/octet-stream"
    }

    companion object {
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "svg")
        private val VIDEO_EXTENSIONS = setOf("mp4", "webm", "mov", "m4v", "mkv", "avi")
        private val AUDIO_EXTENSIONS = setOf("mp3", "wav", "ogg", "m4a", "flac", "aac")
        private val TEXT_EXTENSIONS = setOf(
            "txt", "md", "json", "csv", "log", "xml", "yml", "yaml", "ini", "conf",
            "kt", "java", "py", "js", "css", "html", "htm", "sh", "gradle", "properties"
        )
        private val UNSAFE_INLINE_EXTENSIONS = setOf("svg")

        @Volatile
        private var instance: WifiFileServer? = null

        fun currentInstance(): WifiFileServer? = instance

        fun startServer(port: Int = 8080): WifiFileServer {
            stopServer()
            val server = WifiFileServer(port = port)
            server.start(SOCKET_READ_TIMEOUT, false)
            instance = server
            return server
        }

        fun stopServer() {
            runCatching { instance?.stop() }
            instance = null
        }

        fun generatePin(): String = String.format(Locale.US, "%04d", SecureRandom().nextInt(10000))

        fun getLocalIpAddress(@Suppress("UNUSED_PARAMETER") context: Context): String? {
            return try {
                NetworkInterface.getNetworkInterfaces().asSequence()
                    .filter { it.isUp && !it.isLoopback }
                    .flatMap { it.inetAddresses.asSequence() }
                    .filterIsInstance<Inet4Address>()
                    .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
                    ?.hostAddress
            } catch (_: Exception) {
                null
            }
        }
    }
}
