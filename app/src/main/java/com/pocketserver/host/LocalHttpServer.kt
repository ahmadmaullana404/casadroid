package com.pocketserver.host

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

class LocalHttpServer(
    private val context: Context,
    port: Int = 8080
) : NanoHTTPD(port) {

    private val prefs = context.getSharedPreferences("pocket_server_prefs", Context.MODE_PRIVATE)
    private val cloudRoot: File by lazy {
        val base = Environment.getExternalStorageDirectory() ?: context.filesDir
        File(base, "PocketServerCloud").apply { if (!exists()) mkdirs() }
    }

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri ?: "/"

        return when {
            uri == "/" || uri == "/login.html" -> serveAsset("web/login.html", "text/html; charset=utf-8")
            uri == "/dashboard.html" -> serveAsset("web/dashboard.html", "text/html; charset=utf-8")
            uri == "/storage.html" -> serveAsset("web/storage.html", "text/html; charset=utf-8")
            uri == "/api/stats" -> handleStats()
            uri == "/api/files" -> handleListFiles(session)
            uri == "/api/files/mkdir" && session.method == Method.POST -> handleMkdir(session)
            uri == "/api/files/upload" && session.method == Method.POST -> handleUpload(session)
            uri == "/api/files/download" -> handleDownload(session)
            uri == "/api/files/delete" && session.method == Method.POST -> handleDelete(session)
            uri == "/api/cli/run" && session.method == Method.POST -> handleCliRun(session)
            else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not Found")
        }
    }

    private fun serveAsset(path: String, mimeType: String): Response {
        return try {
            val bytes = context.assets.open(path).use { it.readBytes() }
            newFixedLengthResponse(Response.Status.OK, mimeType, ByteArrayInputStream(bytes), bytes.size.toLong())
        } catch (e: Exception) {
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Asset error: ${e.message}")
        }
    }

    private fun handleStats(): Response {
        val actManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        actManager.getMemoryInfo(memInfo)

        val totalRamMb = memInfo.totalMem / (1024 * 1024)
        val availRamMb = memInfo.availMem / (1024 * 1024)
        val usedRamMb = (totalRamMb - availRamMb).coerceAtLeast(0)

        val stat = StatFs(cloudRoot.path)
        val totalStorageGb = (stat.blockCountLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)
        val availStorageGb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)
        val usedStorageGb = (totalStorageGb - availStorageGb).coerceAtLeast(0.0)

        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else 0
        val tempC = ((batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0)
        val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0

        val json = JSONObject().apply {
            put("ramUsedMb", usedRamMb)
            put("ramTotalMb", totalRamMb)
            put("storageUsedGb", String.format("%.1f", usedStorageGb))
            put("storageTotalGb", String.format("%.1f", totalStorageGb))
            put("batteryPct", batteryPct)
            put("tempC", tempC)
            put("charging", plugged != 0)
            put("passwordSet", prefs.contains("admin_password"))
        }
        return newFixedLengthResponse(Response.Status.OK, "application/json", json.toString())
    }

    private fun handleListFiles(session: IHTTPSession): Response {
        val relPath = session.parms["path"] ?: ""
        val target = File(cloudRoot, relPath).canonicalFile
        if (!target.path.startsWith(cloudRoot.canonicalPath) || !target.exists()) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, "application/json", """{"error":"Invalid path"}""")
        }
        val arr = JSONArray()
        target.listFiles()?.forEach { f ->
            arr.put(JSONObject().apply {
                put("name", f.name)
                put("isDir", f.isDirectory)
                put("size", if (f.isDirectory) 0L else f.length())
                put("lastModified", f.lastModified())
            })
        }
        val res = JSONObject().apply {
            put("path", relPath)
            put("items", arr)
        }
        return newFixedLengthResponse(Response.Status.OK, "application/json", res.toString())
    }

    private fun handleMkdir(session: IHTTPSession): Response {
        val body = HashMap<String, String>()
        session.parseBody(body)
        val relPath = session.parms["path"] ?: ""
        val name = session.parms["name"] ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, "application/json", """{"error":"Missing name"}""")
        val dir = File(File(cloudRoot, relPath), name).canonicalFile
        if (!dir.path.startsWith(cloudRoot.canonicalPath)) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, "application/json", """{"error":"Invalid path"}""")
        }
        dir.mkdirs()
        return newFixedLengthResponse(Response.Status.OK, "application/json", """{"ok":true}""")
    }

    private fun handleUpload(session: IHTTPSession): Response {
        val files = HashMap<String, String>()
        session.parseBody(files)
        val relPath = session.parms["path"] ?: ""
        val fileName = session.parms["filename"] ?: "uploaded.bin"
        val tmpPath = files["file"] ?: files["postData"]
            ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, "application/json", """{"error":"No file"}""")
        val dest = File(File(cloudRoot, relPath), fileName).canonicalFile
        if (!dest.path.startsWith(cloudRoot.canonicalPath)) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, "application/json", """{"error":"Invalid path"}""")
        }
        val tmpFile = File(tmpPath)
        if (tmpFile.exists()) {
            FileInputStream(tmpFile).use { input ->
                FileOutputStream(dest).use { output -> input.copyTo(output) }
            }
        } else {
            dest.writeBytes(tmpPath.toByteArray())
        }
        return newFixedLengthResponse(Response.Status.OK, "application/json", """{"ok":true,"name":"${dest.name}"}""")
    }

    private fun guessMimeType(name: String): String {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".apk") -> "application/vnd.android.package-archive"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".gif") -> "image/gif"
            lower.endsWith(".mp4") -> "video/mp4"
            lower.endsWith(".pdf") -> "application/pdf"
            lower.endsWith(".zip") -> "application/zip"
            lower.endsWith(".txt") || lower.endsWith(".log") || lower.endsWith(".conf") -> "text/plain; charset=utf-8"
            else -> "application/octet-stream"
        }
    }

    private fun handleDownload(session: IHTTPSession): Response {
        val relPath = session.parms["path"] ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Missing path")
        val file = File(cloudRoot, relPath).canonicalFile
        if (!file.path.startsWith(cloudRoot.canonicalPath) || !file.exists() || file.isDirectory) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "File not found")
        }
        val res = newChunkedResponse(Response.Status.OK, guessMimeType(file.name), FileInputStream(file))
        res.addHeader("Content-Disposition", "attachment; filename=\"${file.name}\"")
        res.addHeader("Content-Length", file.length().toString())
        return res
    }

    private fun handleDelete(session: IHTTPSession): Response {
        val files = HashMap<String, String>()
        session.parseBody(files)
        val relPath = session.parms["path"] ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, "application/json", """{"error":"Missing path"}""")
        val target = File(cloudRoot, relPath).canonicalFile
        if (!target.path.startsWith(cloudRoot.canonicalPath) || target.path == cloudRoot.canonicalPath || !target.exists()) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, "application/json", """{"error":"Invalid target"}""")
        }
        target.deleteRecursively()
        return newFixedLengthResponse(Response.Status.OK, "application/json", """{"ok":true}""")
    }

    private fun handleCliRun(session: IHTTPSession): Response {
        return try {
            val body = HashMap<String, String>()
            session.parseBody(body)
            val raw = body["postData"] ?: "{}"
            val cmd = JSONObject(raw).optString("cmd", "").trim()
            if (cmd.isEmpty()) {
                return newFixedLengthResponse(Response.Status.BAD_REQUEST, "application/json", """{"ok":false,"output":"Command kosong"}""")
            }
            val proc = ProcessBuilder("/system/bin/sh", "-c", cmd)
                .directory(cloudRoot)
                .redirectErrorStream(true)
                .start()
            val finished = proc.waitFor(15, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroy()
            }
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            val res = JSONObject().apply {
                put("ok", true)
                put("exitCode", if (finished) proc.exitValue() else -1)
                put("output", if (out.isBlank()) "(Selesai tanpa output)" else out)
            }
            newFixedLengthResponse(Response.Status.OK, "application/json", res.toString())
        } catch (e: Exception) {
            val err = JSONObject().apply {
                put("ok", false)
                put("output", "Error: ${e.message}")
            }
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "application/json", err.toString())
        }
    }
}
