package com.example.dvlavehiclecheck

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.dvlavehiclecheck.databinding.ActivitySettingsBinding

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val prefs = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)

        // Load saved settings or show defaults
        binding.apiKeyEditText.setText(prefs.getString("api_key", ""))
        binding.untaxedUrlEditText.setText(prefs.getString("untaxed_url", "https://contact.dvla.gov.uk/report-untaxed-vehicle"))
        binding.noMotUrlEditText.setText(prefs.getString("no_mot_url", "https://www.westyorkshire.police.uk/LiveChat"))

        binding.saveSettingsButton.setOnClickListener {
            val apiKey = binding.apiKeyEditText.text.toString()
            val untaxedUrl = binding.untaxedUrlEditText.text.toString()
            val noMotUrl = binding.noMotUrlEditText.text.toString()

            prefs.edit()
                .putString("api_key", apiKey)
                .putString("untaxed_url", untaxedUrl)
                .putString("no_mot_url", noMotUrl)
                .apply()

            Toast.makeText(this, "Settings saved", Toast.LENGTH_SHORT).show()
            finish() // Close the settings screen
        }
    }
}