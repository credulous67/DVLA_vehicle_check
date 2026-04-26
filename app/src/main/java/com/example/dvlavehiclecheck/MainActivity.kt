package com.example.dvlavehiclecheck

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.example.dvlavehiclecheck.databinding.ActivityMainBinding
import com.google.android.gms.location.LocationServices
import com.google.gson.Gson
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var dbHelper: DatabaseHelper
    private val gson = Gson()
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private var photoUri: Uri? = null
    private lateinit var photoFile: File

    private val takePictureLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        if (success) photoUri?.let { processImageFromUri(it) }
    }

    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { p ->
        if (p[Manifest.permission.CAMERA] == false) {
            Toast.makeText(this, "Camera permission required for scanning", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        dbHelper = DatabaseHelper(this)
        permissionRequest.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.CAMERA))

        // Version Tracker UI
        try {
            val pInfo = packageManager.getPackageInfo(packageName, 0)
            binding.versionTextView.text = "Build: v${pInfo.versionName}"
        } catch (e: Exception) {
            binding.versionTextView.text = "v?.?"
        }

        updateDatabaseStatus()

        binding.settingsButton.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.regNumberLayout.setEndIconOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                photoFile = File(cacheDir, "temp_plate.jpg")
                photoUri = FileProvider.getUriForFile(this, "$packageName.provider", photoFile)
                takePictureLauncher.launch(photoUri!!)
            } else {
                permissionRequest.launch(arrayOf(Manifest.permission.CAMERA))
            }
        }

        binding.checkButton.setOnClickListener {
            val prefs = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
            val apiKey = prefs.getString("api_key", "") ?: ""
            val reg = binding.regNumberEditText.text.toString().trim().replace(" ", "").uppercase()

            if (apiKey.isEmpty()) {
                Toast.makeText(this, "Please add your API Key in Settings", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (reg.isEmpty()) {
                Toast.makeText(this, "Enter or scan a registration", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            fetchVehicleDetails(apiKey, reg)
        }

        binding.exportButton.setOnClickListener { exportDatabaseToCsvAndEmail() }
    }

    private fun validateAndFix(input: String): String? {
        // 1. Strip all non-alphanumeric (Fixes "-PF08" -> "PF08")
        var clean = input.uppercase().replace(Regex("[^A-Z0-9]"), "")
        val len = clean.length
        if (len < 3 || len > 7) return null

        val chars = clean.toCharArray()

        // OCR Correction Helpers
        fun toNum(c: Char) = when(c) { 'I','L' -> '1'; 'Z' -> '2'; 'S' -> '5'; 'G' -> '6'; 'T' -> '7'; 'B' -> '8'; 'O','D','Q' -> '0'; else -> c }
        fun toAlpha(c: Char) = when(c) { '1' -> 'I'; '2' -> 'Z'; '5' -> 'S'; '6' -> 'G'; '7' -> 'T'; '8' -> 'B'; '0' -> 'O'; else -> c }

        // Era-Specific Logic
        when {
            // CURRENT STANDARD (7 chars: LL NN LLL) - e.g., PY16 LNZ
            len == 7 && clean.substring(0,2).matches(Regex("[A-Z10]{2}")) -> {
                for (i in 0..1) chars[i] = toAlpha(chars[i])
                for (i in 2..3) chars[i] = toNum(chars[i])
                for (i in 4..6) chars[i] = toAlpha(chars[i])
            }

            // PREFIX STYLE (5-7 chars: L (1-3 N) LLL) - e.g., R18 SLP
            len in 5..7 && clean.takeLast(3).contains(Regex("[A-Z10]{3}")) -> {
                chars[0] = toAlpha(chars[0])
                for (i in 1 until (len - 3)) chars[i] = toNum(chars[i])
                for (i in (len - 3) until len) chars[i] = toAlpha(chars[i])
            }
        }

        val fixed = String(chars)

        val currentRegex = Regex("^[A-Z]{2}[0-9]{2}[A-Z]{3}$")
        val classicRegex = Regex("^([A-Z][0-9]{1,3}[A-Z]{3})|([A-Z]{3}[0-9]{1,3}[A-Z])$")
        val cherishedRegex = Regex("^([0-9]{1,4}[A-Z]{1,3})|([A-Z]{1,3}[0-9]{1,4})$")

        return if (currentRegex.matches(fixed) || classicRegex.matches(fixed) || cherishedRegex.matches(fixed)) fixed else null
    }

    private fun processImageFromUri(uri: Uri) {
        lifecycleScope.launch {
            try {
                val image = InputImage.fromFilePath(this@MainActivity, uri)
                recognizer.process(image).addOnSuccessListener { visionText ->
                    var plate: String? = null

                    // Priority 1: Check structured blocks and lines
                    for (block in visionText.textBlocks) {
                        validateAndFix(block.text.replace("\n", ""))?.let { plate = it }
                        if (plate != null) break
                        for (line in block.lines) {
                            validateAndFix(line.text)?.let { plate = it }
                            if (plate != null) break
                        }
                        if (plate != null) break
                    }

                    // Priority 2: Sliding Window scan on raw character stream
                    // 2. SMART FALLBACK: Sliding Window scan on raw character stream
                    if (plate == null) {
                        val fullMess = visionText.text.uppercase().replace(Regex("[^A-Z0-9]"), "")

                        outer@for (len in 7 downTo 4) {
                            if (fullMess.length >= len) {
                                for (i in 0..fullMess.length - len) {
                                    val window = fullMess.substring(i, i + len)

                                    // Use a standard 'if' instead of '.let' to allow 'break@outer'
                                    val validated = validateAndFix(window)
                                    if (validated != null) {
                                        plate = validated
                                        break@outer // This now works perfectly
                                    }
                                }
                            }
                        }
                    }

                    if (plate != null) {
                        binding.regNumberEditText.setText(plate)
                        if (photoFile.exists()) photoFile.delete()
                    } else {
                        showDebugDialog(visionText.textBlocks.flatMap { it.lines }.map { it.text })
                    }
                }
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "OCR Error: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showDebugDialog(lines: List<String>) {
        AlertDialog.Builder(this)
            .setTitle("ALPR Debug")
            .setMessage("No plate matched. OCR saw:\n\n${lines.joinToString("\n")}")
            .setPositiveButton("OK", null).show()
    }

    private fun fetchVehicleDetails(apiKey: String, reg: String) {
        // UI Reset: Clear old data and errors immediately
        binding.progressBar.visibility = View.VISIBLE
        binding.checkButton.isEnabled = false
        binding.resultLayout.visibility = View.GONE
        binding.errorTextView.visibility = View.GONE

        val fused = LocationServices.getFusedLocationProviderClient(this)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            fused.lastLocation.addOnSuccessListener { loc ->
                performApiRequest(apiKey, reg, loc?.latitude ?: 0.0, loc?.longitude ?: 0.0)
            }
        } else {
            performApiRequest(apiKey, reg, 0.0, 0.0)
        }
    }

    private fun performApiRequest(apiKey: String, reg: String, lat: Double, lon: Double) {
        lifecycleScope.launch {
            try {
                val response = RetrofitClient.instance.getVehicleDetails(apiKey, VehicleRequest(reg))
                if (response.isSuccessful) {
                    saveCheckToDb(lat, lon, response.body())
                    displaySuccess(response.body())
                } else {
                    displayError("API Error ${response.code()}")
                }
            } catch (e: Exception) {
                displayError(e.message ?: "Network Fail")
            } finally {
                binding.progressBar.visibility = View.GONE
                binding.checkButton.isEnabled = true
            }
        }
    }

    private fun displayError(msg: String) {
        binding.resultLayout.visibility = View.GONE
        binding.errorTextView.visibility = View.VISIBLE
        binding.errorTextView.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))

        if (msg.contains("404")) {
            binding.errorTextView.text = "⚠️ VEHICLE NOT FOUND\nNo DVLA record exists for this registration."
        } else {
            binding.errorTextView.text = "❌ ERROR\n$msg"
        }
    }

    private fun saveCheckToDb(lat: Double, lon: Double, res: VehicleDetailsResponse?) {
        val v = ContentValues().apply {
            put(DbContract.VehicleEntry.COLUMN_NAME_TIMESTAMP, System.currentTimeMillis())
            put(DbContract.VehicleEntry.COLUMN_NAME_LATITUDE, lat)
            put(DbContract.VehicleEntry.COLUMN_NAME_LONGITUDE, lon)
            put(DbContract.VehicleEntry.COLUMN_NAME_API_RESPONSE, gson.toJson(res))
        }
        dbHelper.writableDatabase.insert(DbContract.VehicleEntry.TABLE_NAME, null, v)
        updateDatabaseStatus()
    }

    private fun displaySuccess(d: VehicleDetailsResponse?) {
        binding.resultLayout.visibility = View.VISIBLE
        binding.errorTextView.visibility = View.GONE
        d?.let {
            binding.vehicleInfoTextView.text = "Registration: ${it.registrationNumber}\nMake: ${it.make}\nColour: ${it.colour}"
            setupStatus(binding.taxStatusTextView, it.taxStatus, "Tax: ${it.taxStatus}", "untaxed_url")
            setupStatus(binding.motStatusTextView, it.motStatus, "MOT: ${it.motStatus}", "no_mot_url")
        }
    }

    private fun setupStatus(tv: android.widget.TextView, status: String?, label: String, urlKey: String) {
        tv.text = label
        val isOk = status?.contains("Taxed", true) == true || status?.contains("Valid", true) == true
        tv.setBackgroundColor(ContextCompat.getColor(this, if (isOk) R.color.status_green_bg else R.color.status_red_bg))
        tv.setOnClickListener {
            if (!isOk) {
                val url = getSharedPreferences("app_prefs", Context.MODE_PRIVATE).getString(urlKey, "")
                if (!url.isNullOrEmpty()) startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
        }
    }

    private fun updateDatabaseStatus() {
        binding.databaseStatusTextView.text = "Records: ${dbHelper.getRecordCount()}"
    }

    private fun exportDatabaseToCsvAndEmail() {
        val db = dbHelper.readableDatabase
        val cursor = db.query(DbContract.VehicleEntry.TABLE_NAME, null, null, null, null, null, null)
        if (cursor.count == 0) {
            Toast.makeText(this, "Database empty", Toast.LENGTH_SHORT).show()
            cursor.close(); return
        }
        val file = File(cacheDir, "DVLA_Export.csv")
        file.bufferedWriter().use { out ->
            out.write("Time,Lat,Lon,Reg,Make,Tax\n")
            while (cursor.moveToNext()) {
                val json = cursor.getString(cursor.getColumnIndexOrThrow(DbContract.VehicleEntry.COLUMN_NAME_API_RESPONSE))
                val res = gson.fromJson(json, VehicleDetailsResponse::class.java)
                out.write("${cursor.getLong(1)},${cursor.getDouble(2)},${cursor.getDouble(3)},${res?.registrationNumber},${res?.make},${res?.taxStatus}\n")
            }
        }
        cursor.close()
        val uri = FileProvider.getUriForFile(this, "$packageName.provider", file)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Export Data"))
    }
}