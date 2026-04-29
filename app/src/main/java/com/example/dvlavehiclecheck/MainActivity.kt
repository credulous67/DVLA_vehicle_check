package com.example.dvlavehiclecheck

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.TextView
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

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var dbHelper: DatabaseHelper
    private val gson = Gson()
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private var photoUri: Uri? = null
    private var photoFile: File? = null

    private val takePictureLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        if (success) photoUri?.let { processImageFromUri(it) }
    }

    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { p ->
        if (p[Manifest.permission.CAMERA] == false) Toast.makeText(this, "Camera required", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        dbHelper = DatabaseHelper(this)
        permissionRequest.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.CAMERA))

        try {
            val pInfo = packageManager.getPackageInfo(packageName, 0)
            binding.versionTextView.text = "Build: v${pInfo.versionName}"
        } catch (e: Exception) {
            binding.versionTextView.text = "Build: v1.1-beta-10"
        }

        updateDatabaseStatus()

        binding.settingsButton.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }

        binding.regNumberLayout.setEndIconOnClickListener {
            val file = File(cacheDir, "temp_plate.jpg")
            photoFile = file
            photoUri = FileProvider.getUriForFile(this, "$packageName.provider", file)
            takePictureLauncher.launch(photoUri!!)
        }

        binding.checkButton.setOnClickListener {
            val prefs = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
            val apiKey = prefs.getString("api_key", "") ?: ""
            val reg = binding.regNumberEditText.text.toString().trim().replace(" ", "").uppercase()

            if (apiKey.isEmpty() || reg.isEmpty()) {
                Toast.makeText(this, "Check API Key and Registration", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            fetchVehicleDetails(apiKey, reg)
        }

        binding.exportButton.setOnClickListener { exportDatabaseToCsvAndEmail() }
    }

    @SuppressLint("MissingPermission")
    private fun fetchVehicleDetails(apiKey: String, reg: String) {
        binding.progressBar.visibility = View.VISIBLE
        binding.checkButton.isEnabled = false
        binding.resultLayout.visibility = View.GONE
        binding.errorTextView.visibility = View.GONE
        binding.verificationStatusTextView.visibility = View.GONE

        LocationServices.getFusedLocationProviderClient(this).lastLocation.addOnSuccessListener { loc ->
            performApiRequest(apiKey, reg, loc?.latitude ?: 0.0, loc?.longitude ?: 0.0)
        }
    }

    private fun performApiRequest(apiKey: String, reg: String, lat: Double, lon: Double) {
        lifecycleScope.launch {
            try {
                val response = RetrofitClient.instance.getVehicleDetails(apiKey, VehicleRequest(reg))
                if (response.isSuccessful) {
                    val data = response.body()
                    saveCheckToDb(lat, lon, data)
                    displaySuccess(data)

                    photoFile?.let { file ->
                        if (file.exists()) {
                            runFullVisualVerification(file, data?.make, data?.colour)
                        }
                    }
                } else {
                    displayError("API ${response.code()}")
                }
            } catch (e: Exception) {
                displayError("Network Fail")
            } finally {
                binding.progressBar.visibility = View.GONE
                binding.checkButton.isEnabled = true
            }
        }
    }

    private fun runFullVisualVerification(file: File, dvlaMake: String?, dvlaColour: String?) {
        lifecycleScope.launch {
            try {
                val bytes = file.readBytes()
                val base64Image = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                val request = VisionRequest(listOf(AnnotateRequest(VisionImage(base64Image), listOf(Feature()))))

                val prefs = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
                val apiKey = prefs.getString("api_key", "") ?: ""

                val response = VisionClient.service.annotateImage(apiKey, request)

                if (response.isSuccessful) {
                    val labels = response.body()?.responses?.firstOrNull()?.labelAnnotations?.map { it.description.uppercase() } ?: emptyList()
                    val colorMatch = checkColorMatch(dvlaColour, labels)
                    val makeMatch = checkMakeMatch(dvlaMake, labels)
                    updateVerificationUI(colorMatch, makeMatch)
                }
            } catch (e: Exception) {
                binding.verificationStatusTextView.visibility = View.VISIBLE
                binding.verificationStatusTextView.text = "Visual Scan Failed"
            }
        }
    }

    private fun checkColorMatch(dvlaColour: String?, aiLabels: List<String>): Boolean {
        if (dvlaColour == null) return false
        val dCol = dvlaColour.uppercase()
        val synonyms = mapOf(
            "GREY" to listOf("SILVER", "GREY", "CHARCOAL", "METALLIC", "IRON", "PLATINUM"),
            "BLUE" to listOf("BLUE", "NAVY", "AQUA", "TEAL", "AZURE"),
            "RED" to listOf("RED", "MAROON", "BURGUNDY", "CRIMSON")
        )
        val targetTerms = synonyms[dCol] ?: listOf(dCol)
        return aiLabels.any { label -> targetTerms.any { term -> label.contains(term) } }
    }

    private fun checkMakeMatch(dvlaMake: String?, aiLabels: List<String>): Boolean {
        if (dvlaMake == null) return false
        val dMake = dvlaMake.uppercase()
        return aiLabels.any { it.contains(dMake) }
    }

    private fun updateVerificationUI(colorMatch: Boolean, makeMatch: Boolean) {
        binding.verificationStatusTextView.visibility = View.VISIBLE
        when {
            colorMatch && makeMatch -> {
                binding.verificationStatusTextView.text = "✓ MATCH: Appearance Verified"
                binding.verificationStatusTextView.setBackgroundColor(Color.parseColor("#C8E6C9"))
                binding.verificationStatusTextView.setTextColor(Color.parseColor("#2E7D32"))
            }
            colorMatch || makeMatch -> {
                binding.verificationStatusTextView.text = "⚠ CAUTION: Partial Visual Match"
                binding.verificationStatusTextView.setBackgroundColor(Color.parseColor("#FFF9C4"))
                binding.verificationStatusTextView.setTextColor(Color.parseColor("#F57F17"))
            }
            else -> {
                binding.verificationStatusTextView.text = "🚨 ALERT: Visual Mismatch Detected!"
                binding.verificationStatusTextView.setBackgroundColor(Color.parseColor("#FFCDD2"))
                binding.verificationStatusTextView.setTextColor(Color.parseColor("#C62828"))
            }
        }
    }

    private fun validateAndFix(input: String): String? {
        var clean = input.uppercase().replace(Regex("[^A-Z0-9]"), "")
        val len = clean.length
        if (len < 3 || len > 7) return null

        val chars = clean.toCharArray()
        fun toNum(c: Char) = when(c) { 'I','L' -> '1'; 'Z' -> '2'; 'S' -> '5'; 'G' -> '6'; 'T' -> '7'; 'B' -> '8'; 'O','D','Q' -> '0'; else -> c }
        fun toAlpha(c: Char) = when(c) { '1' -> 'I'; '2' -> 'Z'; '5' -> 'S'; '6' -> 'G'; '7' -> 'T'; '8' -> 'B'; '0' -> 'O'; else -> c }

        when {
            len == 7 && clean.substring(0,2).matches(Regex("[A-Z10]{2}")) -> {
                for (i in 0..1) chars[i] = toAlpha(chars[i])
                for (i in 2..3) chars[i] = toNum(chars[i])
                for (i in 4..6) chars[i] = toAlpha(chars[i])
            }
            len in 5..7 && clean.takeLast(3).contains(Regex("[A-Z10]{3}")) -> {
                chars[0] = toAlpha(chars[0])
                for (i in 1 until (len - 3)) chars[i] = toNum(chars[i])
                for (i in (len - 3) until len) chars[i] = toAlpha(chars[i])
            }
        }

        val fixed = String(chars)
        val patterns = listOf(
            Regex("^[A-Z]{2}[0-9]{2}[A-Z]{3}$"),
            Regex("^([A-Z][0-9]{1,3}[A-Z]{3})|([A-Z]{3}[0-9]{1,3}[A-Z])$"),
            Regex("^([0-9]{1,4}[A-Z]{1,3})|([A-Z]{1,3}[0-9]{1,4})$")
        )
        return if (patterns.any { it.matches(fixed) }) fixed else null
    }

    private fun processImageFromUri(uri: Uri) {
        lifecycleScope.launch {
            try {
                val image = InputImage.fromFilePath(this@MainActivity, uri)
                recognizer.process(image).addOnSuccessListener { visionText ->
                    var plate: String? = null
                    for (block in visionText.textBlocks) {
                        validateAndFix(block.text.replace("\n", ""))?.let { plate = it }
                        if (plate != null) break
                        for (line in block.lines) {
                            validateAndFix(line.text)?.let { plate = it }
                            if (plate != null) break
                        }
                    }

                    if (plate == null) {
                        val fullMess = visionText.text.uppercase().replace(Regex("[^A-Z0-9]"), "")
                        outer@for (len in 7 downTo 4) {
                            if (fullMess.length >= len) {
                                for (i in 0..fullMess.length - len) {
                                    val window = fullMess.substring(i, i + len)
                                    val validated = validateAndFix(window)
                                    if (validated != null) {
                                        plate = validated
                                        break@outer
                                    }
                                }
                            }
                        }
                    }

                    if (plate != null) binding.regNumberEditText.setText(plate)
                    else showDebugDialog(visionText.textBlocks.flatMap { it.lines }.map { it.text })
                }
            } catch (e: Exception) { Toast.makeText(this@MainActivity, "OCR Error", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun displaySuccess(it: VehicleDetailsResponse?) {
        binding.resultLayout.visibility = View.VISIBLE
        it?.let {
            binding.vehicleInfoTextView.text = "Reg: ${it.registrationNumber}\nMake: ${it.make}\nColour: ${it.colour}"
            val taxLabel = "Tax: ${it.taxStatus} (Due: ${it.taxDueDate ?: "N/A"})"
            val motLabel = "MOT: ${it.motStatus} (Expires: ${it.motExpiryDate ?: "N/A"})"
            setupStatus(binding.taxStatusTextView, it.taxStatus, taxLabel)
            setupStatus(binding.motStatusTextView, it.motStatus, motLabel)
        }
    }

    private fun setupStatus(tv: TextView, status: String?, label: String) {
        tv.text = label
        val isOk = status?.contains("Taxed", true) == true || status?.contains("Valid", true) == true
        tv.setBackgroundColor(ContextCompat.getColor(this, if (isOk) android.R.color.holo_green_dark else android.R.color.holo_red_dark))
        tv.setTextColor(Color.WHITE)
    }

    private fun displayError(msg: String) {
        binding.resultLayout.visibility = View.GONE
        binding.errorTextView.visibility = View.VISIBLE
        binding.errorTextView.text = if (msg.contains("404")) "⚠️ VEHICLE NOT FOUND" else "❌ $msg"
    }

    private fun saveCheckToDb(lat: Double, lon: Double, res: VehicleDetailsResponse?) {
        try {
            val v = ContentValues().apply {
                put(DbContract.VehicleEntry.COLUMN_NAME_TIMESTAMP, System.currentTimeMillis())
                put(DbContract.VehicleEntry.COLUMN_NAME_LATITUDE, lat)
                put(DbContract.VehicleEntry.COLUMN_NAME_LONGITUDE, lon)
                put(DbContract.VehicleEntry.COLUMN_NAME_API_RESPONSE, gson.toJson(res))
            }
            dbHelper.writableDatabase.insert(DbContract.VehicleEntry.TABLE_NAME, null, v)
            updateDatabaseStatus()
        } catch (e: Exception) { e.printStackTrace() }
    }

    private fun updateDatabaseStatus() {
        binding.databaseStatusTextView.text = "Records: ${dbHelper.getRecordCount()}"
    }

    private fun showDebugDialog(lines: List<String>) {
        AlertDialog.Builder(this).setTitle("ALPR Debug").setMessage("OCR saw:\n${lines.joinToString("\n")}").show()
    }

    private fun exportDatabaseToCsvAndEmail() {
        Toast.makeText(this, "Export function triggered", Toast.LENGTH_SHORT).show()
    }
}