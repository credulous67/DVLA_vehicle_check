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
        if (p[Manifest.permission.CAMERA] == false) Toast.makeText(this, "Camera needed for OCR", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        dbHelper = DatabaseHelper(this)
        permissionRequest.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.CAMERA))

        // Version Tracker
        try {
            val pInfo = packageManager.getPackageInfo(packageName, 0)
            binding.versionTextView.text = "Build: v${pInfo.versionName}"
        } catch (e: Exception) { binding.versionTextView.text = "v?.?" }

        updateDatabaseStatus()

        binding.settingsButton.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }

        binding.regNumberLayout.setEndIconOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                photoFile = File(cacheDir, "temp_plate.jpg")
                photoUri = FileProvider.getUriForFile(this, "$packageName.provider", photoFile)
                takePictureLauncher.launch(photoUri!!)
            } else permissionRequest.launch(arrayOf(Manifest.permission.CAMERA))
        }

        binding.checkButton.setOnClickListener {
            val prefs = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
            val apiKey = prefs.getString("api_key", "") ?: ""
            val reg = binding.regNumberEditText.text.toString().trim().replace(" ", "").uppercase()

            if (apiKey.isEmpty()) {
                Toast.makeText(this, "Add API Key in Settings", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (reg.isEmpty()) {
                Toast.makeText(this, "Registration required", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            fetchVehicleDetails(apiKey, reg)
        }

        binding.exportButton.setOnClickListener { exportDatabaseToCsvAndEmail() }
    }

    private fun processImageFromUri(uri: Uri) {
        lifecycleScope.launch {
            try {
                val image = InputImage.fromFilePath(this@MainActivity, uri)
                recognizer.process(image).addOnSuccessListener { visionText ->

                    val currentRegex = Regex("^[A-Z]{2}[0-9]{2}[A-Z]{3}$")
                    val classicRegex = Regex("^([A-Z][0-9]{1,3}[A-Z]{3})|([A-Z]{3}[0-9]{1,3}[A-Z])$")
                    val cherishedRegex = Regex("^([0-9]{1,4}[A-Z]{1,3})|([A-Z]{1,3}[0-9]{1,4})$")

                    fun validateAndFix(input: String): String? {
                        var clean = input.uppercase().replace(Regex("[^A-Z0-9]"), "")
                        if (clean.length == 7) {
                            val chars = clean.toCharArray()
                            for (i in chars.indices) {
                                when (i) {
                                    0, 1, 4, 5, 6 -> {
                                        if (chars[i] == '1') chars[i] = 'I'
                                        if (chars[i] == '0') chars[i] = 'O'
                                    }
                                    2, 3 -> {
                                        if (chars[i] == 'I') chars[i] = '1'
                                        if (chars[i] == 'L') chars[i] = '1'
                                        if (chars[i] == 'O') chars[i] = '0'
                                        if (chars[i] == 'S') chars[i] = '5'
                                        if (chars[i] == 'B') chars[i] = '8'
                                    }
                                }
                            }
                            clean = String(chars)
                        }
                        return if (currentRegex.matches(clean) || classicRegex.matches(clean) || cherishedRegex.matches(clean)) clean else null
                    }

                    var plate: String? = null
                    val debugLines = mutableListOf<String>()

                    for (block in visionText.textBlocks) {
                        val vBlock = validateAndFix(block.text.replace("\n", ""))
                        if (vBlock != null) {
                            plate = vBlock
                            break
                        }
                        for (line in block.lines) {
                            debugLines.add(line.text)
                            val vLine = validateAndFix(line.text)
                            if (vLine != null) {
                                plate = vLine
                                break
                            }
                        }
                        if (plate != null) break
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

                    if (plate != null) {
                        binding.regNumberEditText.setText(plate)
                        if (photoFile.exists()) photoFile.delete()
                    } else {
                        showDebugDialog(debugLines)
                    }
                }
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "OCR Fail: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showDebugDialog(lines: List<String>) {
        AlertDialog.Builder(this)
            .setTitle("ALPR Debug")
            .setMessage("OCR saw these but no match:\n\n${lines.joinToString("\n")}")
            .setPositiveButton("OK", null)
            .show()
    }

    private fun fetchVehicleDetails(apiKey: String, reg: String) {
        binding.progressBar.visibility = View.VISIBLE
        binding.checkButton.isEnabled = false
        val fused = LocationServices.getFusedLocationProviderClient(this)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            fused.lastLocation.addOnSuccessListener { loc -> performApiRequest(apiKey, reg, loc?.latitude ?: 0.0, loc?.longitude ?: 0.0) }
        } else performApiRequest(apiKey, reg, 0.0, 0.0)
    }

    private fun performApiRequest(apiKey: String, reg: String, lat: Double, lon: Double) {
        lifecycleScope.launch {
            try {
                val response = RetrofitClient.instance.getVehicleDetails(apiKey, VehicleRequest(reg))
                if (response.isSuccessful) {
                    saveCheckToDb(lat, lon, response.body())
                    displaySuccess(response.body())
                } else displayError("API Error ${response.code()}")
            } catch (e: Exception) { displayError(e.message ?: "Network Fail") }
            finally {
                binding.progressBar.visibility = View.GONE
                binding.checkButton.isEnabled = true
            }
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
            binding.vehicleInfoTextView.text = "Reg: ${it.registrationNumber}\nMake: ${it.make}\nColour: ${it.colour}"

            // Tax Display with Date
            val taxLabel = "Tax: ${it.taxStatus} (Due: ${it.taxDueDate ?: "N/A"})"
            setupStatus(binding.taxStatusTextView, it.taxStatus, taxLabel, "untaxed_url")

            // MOT Display with Date
            val motLabel = "MOT: ${it.motStatus} (Expires: ${it.motExpiryDate ?: "N/A"})"
            setupStatus(binding.motStatusTextView, it.motStatus, motLabel, "no_mot_url")
        }
    }

    private fun setupStatus(tv: android.widget.TextView, status: String?, label: String, urlKey: String) {
        tv.text = label
        val isOk = status?.contains("Taxed", true) == true || status?.contains("Valid", true) == true
        tv.setBackgroundColor(ContextCompat.getColor(this, if (isOk) R.color.status_green_bg else R.color.status_red_bg))
        tv.setOnClickListener {
            if (!isOk) {
                val url = getSharedPreferences("app_prefs", Context.MODE_PRIVATE).getString(urlKey, "")
                if (!url.isNullOrEmpty()) openUrl(url)
            }
        }
    }

    private fun openUrl(url: String) { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    private fun displayError(m: String) { binding.errorTextView.apply { visibility = View.VISIBLE; text = m } }
    private fun updateDatabaseStatus() {
        val c = dbHelper.getRecordCount()
        binding.databaseStatusTextView.text = "Records: $c"
    }

    private fun exportDatabaseToCsvAndEmail() {
        val db = dbHelper.writableDatabase // Use writable so we can delete later
        val cursor = db.query(DbContract.VehicleEntry.TABLE_NAME, null, null, null, null, null, null)

        if (cursor.count == 0) {
            Toast.makeText(this, "No data to export", Toast.LENGTH_SHORT).show()
            cursor.close()
            return
        }

        val file = File(cacheDir, "VehicleCheckExport.csv")
        try {
            file.bufferedWriter().use { out ->
                out.write("Timestamp,Lat,Lon,Reg,Make,Colour,Tax Status,Tax Due,MOT Status,MOT Expiry\n")
                while (cursor.moveToNext()) {
                    val json = cursor.getString(cursor.getColumnIndexOrThrow(DbContract.VehicleEntry.COLUMN_NAME_API_RESPONSE))
                    val res = gson.fromJson(json, VehicleDetailsResponse::class.java)

                    val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(cursor.getLong(1)))
                    val lat = cursor.getDouble(2)
                    val lon = cursor.getDouble(3)

                    out.write("$timestamp,$lat,$lon,${res?.registrationNumber},${res?.make},${res?.colour}," +
                            "${res?.taxStatus},${res?.taxDueDate ?: "N/A"}," +
                            "${res?.motStatus},${res?.motExpiryDate ?: "N/A"}\n")
                }
            }

            // 1. Trigger the Email
            val uri = FileProvider.getUriForFile(this, "$packageName.provider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_EMAIL, arrayOf("steve@credulous.org"))
                putExtra(Intent.EXTRA_SUBJECT, "Vehicle Check Data Export")
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Send Export via..."))

            // 2. Clear the Database
            db.delete(DbContract.VehicleEntry.TABLE_NAME, null, null)

            // 3. Update Preferences & UI
            getSharedPreferences("app_prefs", Context.MODE_PRIVATE).edit()
                .putLong("last_export_date", System.currentTimeMillis()).apply()

            updateDatabaseStatus()
            Toast.makeText(this, "Database cleared and export ready", Toast.LENGTH_SHORT).show()

        } catch (e: Exception) {
            Toast.makeText(this, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
        } finally {
            cursor.close()
        }
    }
}