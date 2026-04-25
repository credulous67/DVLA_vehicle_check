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

        binding.apiKeyEditText.setText(prefs.getString("api_key", ""))
        binding.untaxedUrlEditText.setText(prefs.getString("untaxed_url", "https://contact.dvla.gov.uk/report-untaxed-vehicle"))
        binding.noMotUrlEditText.setText(prefs.getString("no_mot_url", "https://www.westyorkshire.police.uk/LiveChat"))

        binding.saveSettingsButton.setOnClickListener {
            prefs.edit()
                .putString("api_key", binding.apiKeyEditText.text.toString().trim())
                .putString("untaxed_url", binding.untaxedUrlEditText.text.toString().trim())
                .putString("no_mot_url", binding.noMotUrlEditText.text.toString().trim())
                .apply()

            Toast.makeText(this, "Settings saved", Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}