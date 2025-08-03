package com.example.dvlavehiclecheck

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.example.dvlavehiclecheck.databinding.ActivityMainBinding
import com.google.android.gms.location.LocationServices
import com.google.gson.Gson
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var dbHelper: DatabaseHelper
    private val gson = Gson()

    private val locationPermissionRequest = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        when {
            permissions.getOrDefault(Manifest.permission.ACCESS_FINE_LOCATION, false) -> {
                Toast.makeText(this, "Location permission granted.", Toast.LENGTH_SHORT).show()
            }
            permissions.getOrDefault(Manifest.permission.ACCESS_COARSE_LOCATION, false) -> {
                Toast.makeText(this, "Approximate location only.", Toast.LENGTH_SHORT).show()
            } else -> {
            Toast.makeText(this, "Location permission denied.", Toast.LENGTH_SHORT).show()
        }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        dbHelper = DatabaseHelper(this)

        requestLocationPermission()
        updateDatabaseStatus()

        binding.settingsButton.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.checkButton.setOnClickListener {
            val prefs = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
            val apiKey = prefs.getString("api_key", "") ?: ""
            val regNumber = binding.regNumberEditText.text.toString().trim().replace(" ", "").uppercase(Locale.ROOT)

            if (apiKey.isEmpty()) {
                Toast.makeText(this, getString(R.string.error_api_key_not_found), Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            if (regNumber.isEmpty()) {
                Toast.makeText(this, getString(R.string.error_reg_number_required), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            fetchVehicleDetails(apiKey, regNumber)
        }

        binding.exportButton.setOnClickListener {
            exportDatabaseToCsvAndEmail()
        }
    }

    private fun requestLocationPermission() {
        locationPermissionRequest.launch(arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    private fun fetchVehicleDetails(apiKey: String, regNumber: String) {
        binding.progressBar.visibility = View.VISIBLE
        binding.checkButton.isEnabled = false
        binding.resultLayout.visibility = View.GONE
        binding.errorTextView.visibility = View.GONE

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Location permission is required to save data.", Toast.LENGTH_LONG).show()
            binding.progressBar.visibility = View.GONE
            binding.checkButton.isEnabled = true
            return
        }

        val fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        fusedLocationClient.lastLocation.addOnSuccessListener { location ->
            val latitude = location?.latitude ?: 0.0
            val longitude = location?.longitude ?: 0.0

            lifecycleScope.launch {
                try {
                    val request = VehicleRequest(registrationNumber = regNumber)
                    val response = RetrofitClient.instance.getVehicleDetails(apiKey, request)

                    if (response.isSuccessful) {
                        val vehicleDetails = response.body()
                        saveCheckToDb(latitude, longitude, vehicleDetails)
                        displaySuccess(vehicleDetails)
                    } else {
                        val errorBody = response.errorBody()?.string() ?: "Unknown error"
                        displayError("Error ${response.code()}: $errorBody")
                    }
                } catch (e: Exception) {
                    displayError("Network request failed: ${e.message}")
                } finally {
                    binding.progressBar.visibility = View.GONE
                    binding.checkButton.isEnabled = true
                }
            }
        }
    }

    private fun saveCheckToDb(latitude: Double, longitude: Double, response: VehicleDetailsResponse?) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put(DbContract.VehicleEntry.COLUMN_NAME_TIMESTAMP, System.currentTimeMillis())
            put(DbContract.VehicleEntry.COLUMN_NAME_LATITUDE, latitude)
            put(DbContract.VehicleEntry.COLUMN_NAME_LONGITUDE, longitude)
            put(DbContract.VehicleEntry.COLUMN_NAME_API_RESPONSE, gson.toJson(response))
        }
        db.insert(DbContract.VehicleEntry.TABLE_NAME, null, values)
        updateDatabaseStatus()
    }

    private fun exportDatabaseToCsvAndEmail() {
        val db = dbHelper.readableDatabase
        val cursor = db.query(DbContract.VehicleEntry.TABLE_NAME, null, null, null, null, null, null)

        if (cursor.count == 0) {
            Toast.makeText(this, "No data to export.", Toast.LENGTH_SHORT).show()
            cursor.close()
            return
        }

        val csvFile = createCsvFile()

        try {
            csvFile.bufferedWriter().use { out ->
                out.write("Timestamp,Latitude,Longitude,RegistrationNumber,Make,Year,Colour,TaxStatus,TaxDueDate,MOTStatus,MOTExpiry\n")
                while (cursor.moveToNext()) {
                    val timestamp = cursor.getLong(cursor.getColumnIndexOrThrow(DbContract.VehicleEntry.COLUMN_NAME_TIMESTAMP))
                    val latitude = cursor.getDouble(cursor.getColumnIndexOrThrow(DbContract.VehicleEntry.COLUMN_NAME_LATITUDE))
                    val longitude = cursor.getDouble(cursor.getColumnIndexOrThrow(DbContract.VehicleEntry.COLUMN_NAME_LONGITUDE))
                    val jsonResponse = cursor.getString(cursor.getColumnIndexOrThrow(DbContract.VehicleEntry.COLUMN_NAME_API_RESPONSE))
                    val details = gson.fromJson(jsonResponse, VehicleDetailsResponse::class.java)
                    val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(timestamp))

                    out.write("\"$date\",$latitude,$longitude,${details?.registrationNumber ?: ""},${details?.make ?: ""},${details?.yearOfManufacture ?: ""},${details?.colour ?: ""},${details?.taxStatus ?: ""},${details?.taxDueDate ?: ""},${details?.motStatus ?: ""},${details?.motExpiryDate ?: ""}\n")
                }
            }
            cursor.close()
            emailCsvFile(csvFile)
        } catch (e: Exception) {
            Toast.makeText(this, "Failed to write CSV file.", Toast.LENGTH_SHORT).show()
            e.printStackTrace()
        }
    }

    private fun createCsvFile(): File {
        val deviceName = Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
        val fileName = "${deviceName.replace(" ", "_")}_${date}.csv"
        return File(cacheDir, fileName)
    }

    private fun emailCsvFile(file: File) {
        val fileUri = FileProvider.getUriForFile(this, "${applicationContext.packageName}.provider", file)

        val emailIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_EMAIL, arrayOf("steve@credulous.org"))
            putExtra(Intent.EXTRA_SUBJECT, "Vehicle Check Data: ${file.name}")
            putExtra(Intent.EXTRA_TEXT, "Attached is the vehicle check data.")
            putExtra(Intent.EXTRA_STREAM, fileUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        try {
            startActivity(Intent.createChooser(emailIntent, "Send email..."))
            clearDatabase()
        } catch (e: Exception) {
            Toast.makeText(this, "No email app found.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearDatabase() {
        val db = dbHelper.writableDatabase
        db.delete(DbContract.VehicleEntry.TABLE_NAME, null, null)
        Toast.makeText(this, "Database cleared.", Toast.LENGTH_SHORT).show()

        val prefs = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        prefs.edit().putLong("last_export_date", System.currentTimeMillis()).apply()
        updateDatabaseStatus()
    }

    private fun updateDatabaseStatus() {
        val recordCount = dbHelper.getRecordCount()
        val prefs = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        val lastExportTimestamp = prefs.getLong("last_export_date", 0)

        val lastExportDate = if (lastExportTimestamp == 0L) {
            "Never"
        } else {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(lastExportTimestamp))
        }

        binding.databaseStatusTextView.text = getString(R.string.database_status, recordCount, lastExportDate)
    }

    private fun displaySuccess(details: VehicleDetailsResponse?) {
        binding.resultLayout.visibility = View.VISIBLE
        binding.errorTextView.visibility = View.GONE

        if (details != null) {
            binding.regNumberEditText.text?.clear()

            val infoText = """
                Registration: ${details.registrationNumber ?: "N/A"}
                Make: ${details.make ?: "N/A"}
                Year: ${details.yearOfManufacture ?: "N/A"}
                Colour: ${details.colour ?: "N/A"}
            """.trimIndent()
            binding.vehicleInfoTextView.text = infoText

            val prefs = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
            val untaxedUrl = prefs.getString("untaxed_url", "https://contact.dvla.gov.uk/report-untaxed-vehicle")
            val noMotUrl = prefs.getString("no_mot_url", "https://www.westyorkshire.police.uk/LiveChat")

            binding.taxStatusTextView.text = "Tax: ${details.taxStatus ?: "N/A"} (Due: ${details.taxDueDate ?: "N/A"})"
            if (details.taxStatus?.equals("Taxed", ignoreCase = true) == true) {
                binding.taxStatusTextView.setBackgroundColor(ContextCompat.getColor(this, R.color.status_green_bg))
                binding.taxStatusTextView.setOnClickListener(null)
            } else {
                binding.taxStatusTextView.setBackgroundColor(ContextCompat.getColor(this, R.color.status_red_bg))
                binding.taxStatusTextView.setOnClickListener {
                    openUrl(untaxedUrl!!)
                }
            }

            binding.motStatusTextView.text = "MOT: ${details.motStatus ?: "N/A"} (Expires: ${details.motExpiryDate ?: "N/A"})"
            val isMotOk = details.motStatus?.equals("Valid", ignoreCase = true) == true ||
                    details.motStatus?.equals("No details held by DVLA", ignoreCase = true) == true

            if (isMotOk) {
                binding.motStatusTextView.setBackgroundColor(ContextCompat.getColor(this, R.color.status_green_bg))
                binding.motStatusTextView.setOnClickListener(null)
            } else {
                binding.motStatusTextView.setBackgroundColor(ContextCompat.getColor(this, R.color.status_red_bg))
                binding.motStatusTextView.setOnClickListener {
                    openUrl(noMotUrl!!)
                }
            }
        } else {
            displayError(getString(R.string.error_no_details_found))
        }
    }

    private fun openUrl(url: String) {
        val intent = Intent(Intent.ACTION_VIEW)
        intent.data = Uri.parse(url)
        startActivity(intent)
    }

    private fun displayError(errorMessage: String) {
        binding.resultLayout.visibility = View.GONE
        binding.errorTextView.visibility = View.VISIBLE
        binding.errorTextView.text = errorMessage
    }
}