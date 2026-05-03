package com.smartnav

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.navigation.findNavController
import com.smartnav.databinding.ActivityMainBinding

/**
 * MainActivity hosts a NavHostFragment that switches between:
 *   - HomeFragment (landing screen with two big buttons)
 *   - CameraFragment (obstacle detection)
 *   - NavigationFragment (Google Maps + voice directions)
 *   - SettingsFragment (TTS speed, confidence threshold)
 *
 * Keeping a single Activity is the recommended modern Android pattern.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
    }

    override fun onSupportNavigateUp(): Boolean {
        return findNavController(R.id.nav_host_fragment).navigateUp()
                || super.onSupportNavigateUp()
    }
}
