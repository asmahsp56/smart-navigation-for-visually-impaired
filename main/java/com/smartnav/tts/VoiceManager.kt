package com.smartnav.tts

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.smartnav.detection.DetectionResult
import java.util.Locale

/**
 * Smart voice feedback for visually impaired users.
 *
 * KEY DESIGN: We do NOT speak every detection. With many objects in frame,
 * naive announcement causes stuttering chaos that is useless (and stressful)
 * for a blind user. Instead:
 *
 *   1. Caller passes the WHOLE list of detections per frame (not one at a time)
 *   2. We pick ONE best announcement per "speaking window" (default 2.5s)
 *   3. Within that announcement, we GROUP same-class objects
 *      ("two people ahead" instead of "person ahead" twice)
 *   4. We always prioritize CLOSE > MEDIUM > FAR
 *   5. We suppress repeats — if scene didn't change meaningfully, we stay silent
 *   6. CLOSE objects can interrupt with urgent tone, but only once per object
 *
 * The user hears at most ~24 alerts/minute, each one short and actionable.
 */
class VoiceManager(context: Context) : TextToSpeech.OnInitListener {

    companion object {
        private const val TAG = "VoiceManager"

        // Minimum spacing between regular announcements
        private const val SPEAK_INTERVAL_MS = 2_500L

        // Urgent (CLOSE) re-announcement spacing for the same hazard
        private const val URGENT_INTERVAL_MS = 4_000L

        // If the scene "summary" hasn't changed, stay silent this long
        private const val SCENE_REPEAT_INTERVAL_MS = 6_000L
    }

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext, this)
    private var isReady = false

    @Volatile var speechRate: Float = 1.1f  // slightly faster — feels more responsive
        set(value) {
            field = value
            if (isReady) tts.setSpeechRate(value)
        }

    // Time of last spoken announcement (any kind)
    private var lastSpokenAt: Long = 0L

    // Last spoken sentence — used to detect "scene didn't change"
    private var lastSentence: String = ""
    private var lastSentenceAt: Long = 0L

    // Track last urgent announcement per object class so we don't spam warnings
    private val lastUrgentAt = mutableMapOf<String, Long>()

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts.setLanguage(Locale.US)
            isReady = result != TextToSpeech.LANG_MISSING_DATA &&
                    result != TextToSpeech.LANG_NOT_SUPPORTED
            tts.setSpeechRate(speechRate)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {}
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {}
            })
            if (isReady) Log.d(TAG, "TTS ready") else Log.e(TAG, "TTS language not supported")
        } else {
            Log.e(TAG, "TTS init failed: $status")
        }
    }

    /** General-purpose speak — for greetings, navigation directions, status messages. */
    fun speak(text: String, flush: Boolean = false) {
        if (!isReady) return
        val mode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        tts.speak(text, mode, null, "smartnav_msg")
        lastSpokenAt = System.currentTimeMillis()
    }

    /**
     * Announce the current scene based on ALL detections in the frame.
     * Call this once per frame (or every Nth frame) with the full list.
     *
     * The function decides whether to speak, what to say, and how urgently.
     */
    fun announceScene(detections: List<DetectionResult>, viewWidth: Int) {
        if (!isReady || detections.isEmpty()) return

        val now = System.currentTimeMillis()

        // ---- Step 1: Check for urgent (CLOSE) hazard. Speaks even if we're mid-sentence. ----
        val closest = detections
            .filter { it.riskLevel == DetectionResult.RiskLevel.CLOSE }
            .maxByOrNull { it.box.width() * it.box.height() }

        if (closest != null) {
            val key = closest.label
            val lastWarn = lastUrgentAt[key] ?: 0L
            if (now - lastWarn >= URGENT_INTERVAL_MS) {
                val sentence = buildUrgent(closest, viewWidth)
                forceSpeak(sentence)
                lastUrgentAt[key] = now
                lastSentence = sentence
                lastSentenceAt = now
                lastSpokenAt = now
                return
            }
            // Otherwise we already warned recently about this — fall through to normal logic
        }

        // ---- Step 2: Throttle — don't speak too often ----
        if (now - lastSpokenAt < SPEAK_INTERVAL_MS) return
        if (tts.isSpeaking) return

        // ---- Step 3: Build a single grouped sentence describing the scene ----
        val sentence = buildSceneSentence(detections, viewWidth) ?: return

        // ---- Step 4: Suppress repeats (don't say the same thing 5 times in a row) ----
        if (sentence == lastSentence && (now - lastSentenceAt) < SCENE_REPEAT_INTERVAL_MS) {
            return
        }

        // Speak it
        tts.speak(sentence, TextToSpeech.QUEUE_FLUSH, null, "smartnav_scene")
        lastSentence = sentence
        lastSentenceAt = now
        lastSpokenAt = now
    }

    /** Speak immediately, killing anything queued. Used for danger alerts. */
    private fun forceSpeak(text: String) {
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "smartnav_urgent")
    }

    // ----------------------------------------------------------------------
    //                           SENTENCE BUILDERS
    // ----------------------------------------------------------------------

    /** Urgent warning for one CLOSE object. */
    private fun buildUrgent(d: DetectionResult, viewW: Int): String {
        val obj = d.label.replaceFirstChar { it.uppercase() }
        return when (d.horizontalPosition(viewW)) {
            DetectionResult.Position.LEFT   -> "Warning, $obj close on your left"
            DetectionResult.Position.CENTER -> "Stop! $obj directly ahead"
            DetectionResult.Position.RIGHT  -> "Warning, $obj close on your right"
        }
    }

    /**
     * Build ONE concise English sentence summarizing the scene.
     *
     * Strategy:
     *   - Bucket detections by horizontal position (left / ahead / right)
     *   - Within each bucket, pick the most relevant 1-2 classes (highest priority)
     *   - Combine duplicate classes ("two chairs", "three people")
     *   - Keep sentence short (max ~12 words)
     */
    private fun buildSceneSentence(detections: List<DetectionResult>, viewW: Int): String? {
        // Bucket by position
        val left   = mutableListOf<DetectionResult>()
        val center = mutableListOf<DetectionResult>()
        val right  = mutableListOf<DetectionResult>()
        for (d in detections) {
            when (d.horizontalPosition(viewW)) {
                DetectionResult.Position.LEFT   -> left.add(d)
                DetectionResult.Position.CENTER -> center.add(d)
                DetectionResult.Position.RIGHT  -> right.add(d)
            }
        }

        // For each bucket, pick a single phrase like "two people" or "a chair and a sofa"
        val leftPhrase   = phraseFor(left)
        val centerPhrase = phraseFor(center)
        val rightPhrase  = phraseFor(right)

        // Build the final sentence — keep only the buckets that have content.
        // Prioritize CENTER (most important for someone walking).
        val parts = mutableListOf<String>()
        if (centerPhrase != null) parts.add("$centerPhrase ahead")
        if (leftPhrase   != null) parts.add("$leftPhrase on your left")
        if (rightPhrase  != null) parts.add("$rightPhrase on your right")

        if (parts.isEmpty()) return null

        // Limit to 2 phrases max — three is too much for one breath
        val trimmed = parts.take(2)
        return trimmed.joinToString(", ").replaceFirstChar { it.uppercase() }
    }

    /**
     * Turn a list of detections in one bucket into a short noun phrase.
     * Examples:
     *    [person, person]               → "two people"
     *    [chair]                        → "a chair"
     *    [chair, sofa]                  → "a chair and a sofa"
     *    [person, person, person, dog]  → "three people"   (drops less prominent classes)
     *    []                             → null
     */
    private fun phraseFor(group: List<DetectionResult>): String? {
        if (group.isEmpty()) return null

        // Count by class, then sort by total prominence (sum of box areas)
        val byClass = group.groupBy { it.label }
            .toList()
            .sortedByDescending { (_, v) -> v.sumOf { (it.box.width() * it.box.height()).toDouble() } }

        // Take at most 2 classes per bucket so the sentence stays short
        val top = byClass.take(2)

        val pieces = top.map { (label, list) ->
            countedNoun(label, list.size)
        }

        return when (pieces.size) {
            1 -> pieces[0]
            2 -> "${pieces[0]} and ${pieces[1]}"
            else -> pieces[0]
        }
    }

    /** "person" + 2 → "two people". Handles common irregulars. */
    private fun countedNoun(label: String, count: Int): String {
        val plural = pluralize(label, count)
        return when {
            count == 1 -> "${article(label)} $label"
            count == 2 -> "two $plural"
            count == 3 -> "three $plural"
            count == 4 -> "four $plural"
            else       -> "several $plural"
        }
    }

    private fun article(word: String): String {
        if (word.isEmpty()) return "a"
        val first = word[0].lowercaseChar()
        return if (first in setOf('a', 'e', 'i', 'o', 'u')) "an" else "a"
    }

    private fun pluralize(word: String, count: Int): String {
        if (count <= 1) return word
        // Common irregulars in COCO labels
        return when (word) {
            "person"       -> "people"
            "mouse"        -> "mice"
            "knife"        -> "knives"
            "bus"          -> "buses"
            "bench"        -> "benches"
            "couch"        -> "couches"
            "sandwich"     -> "sandwiches"
            "scissors"     -> "scissors"
            "skis"         -> "skis"
            "sports ball"  -> "sports balls"
            "traffic light"-> "traffic lights"
            "stop sign"    -> "stop signs"
            "fire hydrant" -> "fire hydrants"
            "wine glass"   -> "wine glasses"
            "potted plant" -> "potted plants"
            "dining table" -> "dining tables"
            "cell phone"   -> "cell phones"
            "hair drier"   -> "hair dryers"
            "teddy bear"   -> "teddy bears"
            else           -> word + "s"
        }
    }

    fun shutdown() {
        if (isReady) tts.stop()
        tts.shutdown()
    }
}