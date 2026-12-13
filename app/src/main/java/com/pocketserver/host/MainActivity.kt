package com.pocketserver.host

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvIpAddress: TextView
    private lateinit var progressInstall: ProgressBar
    private lateinit var tvProgressLabel: TextView
    private lateinit var btnInstall: Button
    private lateinit var btnToggleServer: Button
    private lateinit var btnPassword: Button

    private val prefs by lazy {
        getSharedPreferences("pocket_server_prefs", Context.MODE_PRIVATE)
    }
    private val handler = Handler(Looper.getMainLooper())
    private var isRunning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvIpAddress = findViewById(R.id.tvIpAddress)
        progressInstall = findViewById(R.id.progressInstall)
        tvProgressLabel = findViewById(R.id.tvProgressLabel)
        btnInstall = findViewById(R.id.btnInstall)
        btnToggleServer = findViewById(R.id.btnToggleServer)
        btnPassword = findViewById(R.id.btnPassword)

        requestStoragePermissionIfNeeded()
        refreshUiState()
        checkForGitHubUpdate()

        btnInstall.setOnClickListener { runCoreInstall() }
        btnToggleServer.setOnClickListener {
            if (isRunning) stopServer() else startServer()
        }
        btnPassword.setOnClickListener { showPasswordDialog(allowCancel = true) }
    }

    private fun checkForGitHubUpdate() {
        val versionUrl = "https://raw.githubusercontent.com/ahmadmaullana404/casadroid/main/version.json?t=" + System.currentTimeMillis()
        Thread {
            try {
                val conn = URL(versionUrl).openConnection() as HttpURLConnection
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                if (conn.responseCode == 200) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(body)
                    val remoteCode = json.optInt("versionCode", BuildConfig.VERSION_CODE)
                    val remoteName = json.optString("versionName", "latest")
                    val apkUrl = json.optString("apkUrl", "https://github.com/ahmadmaullana404/casadroid/releases/latest")
                    val notes = json.optString("notes", "Versi terbaru tersedia di GitHub.")

                    if (remoteCode > BuildConfig.VERSION_CODE) {
                        handler.post {
                            if (!isFinishing) {
                                AlertDialog.Builder(this@MainActivity)
                                    .setTitle("Update Tersedia (v$remoteName)")
                                    .setMessage("Versi terpasang: v${BuildConfig.VERSION_NAME}\nVersi baru: v$remoteName\n\n$notes")
                                    .setPositiveButton("Download APK") { _, _ ->
                                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(apkUrl)))
                                    }
                                    .setNegativeButton("Nanti", null)
                                    .show()
                            }
                        }
                    }
                }
                conn.disconnect()
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun requestStoragePermissionIfNeeded() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            val readPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
            val writePerm = ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            if (readPerm != PackageManager.PERMISSION_GRANTED || writePerm != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
                    200
                )
            }
        }
    }

    private fun runCoreInstall() {
        btnInstall.isEnabled = false
        progressInstall.visibility = View.VISIBLE
        tvProgressLabel.visibility = View.VISIBLE

        val steps = listOf(
            25 to "Menyiapkan folder penyimpanan cloud...",
            60 to "Menyiapkan layanan web & API...",
            100 to "Instalasi core selesai!"
        )

        var idx = 0
        val runnable = object : Runnable {
            override fun run() {
                if (idx < steps.size) {
                    val (pct, label) = steps[idx]
                    progressInstall.progress = pct
                    tvProgressLabel.text = label
                    idx++
                    handler.postDelayed(this, 450)
                } else {
                    val base = Environment.getExternalStorageDirectory() ?: filesDir
                    File(base, "PocketServerCloud").apply { if (!exists()) mkdirs() }
                    prefs.edit().putBoolean("core_installed", true).apply()
                    if (!prefs.contains("admin_password")) {
                        prefs.edit().putString("admin_password", "admin123").apply()
                    }
                    refreshUiState()
                    showPasswordDialog(allowCancel = false)
                }
            }
        }
        handler.post(runnable)
    }

    private fun showPasswordDialog(allowCancel: Boolean) {
        val input = EditText(this).apply {
            hint = "Masukkan password baru (opsional)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
            addView(input)
        }

        val builder = AlertDialog.Builder(this)
            .setTitle("Atur Password Admin")
            .setMessage("Username default: admin\nBuat password sendiri atau pakai default (admin123).")
            .setView(container)
            .setPositiveButton("Simpan Password") { _, _ ->
                val custom = input.text.toString().trim()
                val finalPass = if (custom.isEmpty()) "admin123" else custom
                prefs.edit().putString("admin_password", finalPass).apply()
                Toast.makeText(this, "Password tersimpan", Toast.LENGTH_SHORT).show()
                startServer()
            }
            .setNeutralButton("Pakai Default (admin123)") { _, _ ->
                prefs.edit().putString("admin_password", "admin123").apply()
                Toast.makeText(this, "Memakai password default: admin123", Toast.LENGTH_SHORT).show()
                startServer()
            }

        if (allowCancel) {
            builder.setNegativeButton("Tutup", null)
        } else {
            builder.setCancelable(false)
        }

        builder.show()
    }

    private fun startServer() {
        val intent = Intent(this, ServerForegroundService::class.java).apply {
            action = ServerForegroundService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
        isRunning = true
        refreshUiState()
    }

    private fun stopServer() {
        val intent = Intent(this, ServerForegroundService::class.java).apply {
            action = ServerForegroundService.ACTION_STOP
        }
        startService(intent)
        isRunning = false
        refreshUiState()
    }

    private fun refreshUiState() {
        val installed = prefs.getBoolean("core_installed", false)
        btnInstall.isEnabled = !installed
        btnToggleServer.isEnabled = installed
        btnPassword.isEnabled = installed

        val ip = getLocalIpAddress()
        if (!installed) {
            tvStatus.text = "Status: Belum Terpasang (Klik Install)"
            tvIpAddress.text = "IP: -"
        } else if (isRunning) {
            tvStatus.text = "Status: Server Berjalan (v${BuildConfig.VERSION_NAME})"
            tvIpAddress.text = "http://$ip:8080"
            btnToggleServer.text = "Stop Server"
        } else {
            tvStatus.text = "Status: Server Berhenti (v${BuildConfig.VERSION_NAME})"
            tvIpAddress.text = "http://$ip:8080"
            btnToggleServer.text = "Start Server"
        }
    }

    private fun getLocalIpAddress(): String {
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val ipInt = wm.connectionInfo?.ipAddress ?: 0
        if (ipInt == 0) return "127.0.0.1"
        return String.format(
            Locale.US,
            "%d.%d.%d.%d",
            ipInt and 0xff,
            ipInt shr 8 and 0xff,
            ipInt shr 16 and 0xff,
            ipInt shr 24 and 0xff
        )
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
