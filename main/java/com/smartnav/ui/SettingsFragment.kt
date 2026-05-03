package com.smartnav.ui

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.google.android.material.slider.Slider
import com.smartnav.databinding.FragmentSettingsBinding

/**
 * Persists user preferences via SharedPreferences:
 *   - TTS speech rate
 *   - Detection confidence threshold
 *   - Alert sound toggle
 *
 * The detector + voice manager read these values on startup.
 */
class SettingsFragment : Fragment() {

    companion object {
        private const val PREFS = "smartnav_prefs"
        const val KEY_SPEECH_RATE = "speech_rate"
        const val KEY_CONFIDENCE = "confidence"
        const val KEY_ALERT_SOUNDS = "alert_sounds"
    }

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val prefs = requireContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        binding.sliderSpeed.value = prefs.getFloat(KEY_SPEECH_RATE, 1.0f)
        binding.sliderConfidence.value = prefs.getFloat(KEY_CONFIDENCE, 0.50f)
        binding.switchAlertSounds.isChecked = prefs.getBoolean(KEY_ALERT_SOUNDS, true)

        binding.sliderSpeed.addOnChangeListener(Slider.OnChangeListener { _, value, _ ->
            prefs.edit().putFloat(KEY_SPEECH_RATE, value).apply()
            binding.tvSpeedValue.text = "%.1fx".format(value)
        })
        binding.tvSpeedValue.text = "%.1fx".format(binding.sliderSpeed.value)

        binding.sliderConfidence.addOnChangeListener(Slider.OnChangeListener { _, value, _ ->
            prefs.edit().putFloat(KEY_CONFIDENCE, value).apply()
            binding.tvConfidenceValue.text = "${(value * 100).toInt()}%"
        })
        binding.tvConfidenceValue.text = "${(binding.sliderConfidence.value * 100).toInt()}%"

        binding.switchAlertSounds.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(KEY_ALERT_SOUNDS, checked).apply()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
