package com.smartnav.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.smartnav.R
import com.smartnav.databinding.FragmentHomeBinding
import com.smartnav.tts.VoiceManager

/**
 * Landing screen.
 *
 * On launch we greet the user via TTS so they know the app is ready.
 * Two huge buttons (≥ 80dp) take them to detection or navigation.
 */
class HomeFragment : Fragment() {

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!
    private var voice: VoiceManager? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        voice = VoiceManager(requireContext())

        // Greet after a short delay so TTS engine has time to initialize
        Handler(Looper.getMainLooper()).postDelayed({
            voice?.speak("Smart Navigation is ready. Tap detection to find obstacles, or tap navigation to start a route.")
        }, 800)

        binding.btnDetection.setOnClickListener {
            voice?.speak("Starting obstacle detection.", flush = true)
            findNavController().navigate(R.id.action_home_to_camera)
        }
        binding.btnNavigation.setOnClickListener {
            voice?.speak("Starting navigation.", flush = true)
            findNavController().navigate(R.id.action_home_to_navigation)
        }
        binding.btnSettings.setOnClickListener {
            findNavController().navigate(R.id.action_home_to_settings)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        voice?.shutdown()
        voice = null
        _binding = null
    }
}
