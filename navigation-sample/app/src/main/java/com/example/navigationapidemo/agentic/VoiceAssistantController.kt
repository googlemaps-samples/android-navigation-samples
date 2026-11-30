/*
 * Copyright 2026 Google LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.example.navigationapidemo.agentic

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.google.android.libraries.navigation.AudioGuidanceSettings
import com.google.android.libraries.navigation.AudioGuidanceSettings.GuidanceMode
import com.google.android.libraries.navigation.AudioGuidanceSettings.VolumeLevel
import com.google.android.libraries.navigation.Navigator
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Listener callbacks surfaced from [SpeechRecognizerPort]. */
interface SpeechRecognitionCallbacks {
    fun onTranscript(transcript: String?)

    fun onError(errorCode: Int)
}

/** Thin abstraction over Android [SpeechRecognizer] for offline JVM testing. */
interface SpeechRecognizerPort {
    fun setCallbacks(callbacks: SpeechRecognitionCallbacks)

    fun startListening(languageTag: String)

    fun cancel()

    fun destroy()
}

/** Thin abstraction over Android [TextToSpeech] for offline JVM testing. */
interface TextToSpeechPort {
    fun setOnUtteranceFinished(listener: (utteranceId: String?) -> Unit)

    fun speak(text: String, utteranceId: String): Int

    fun stop()

    fun shutdown()
}

/** Thin abstraction over [AudioManager] focus transitions for offline JVM testing. */
interface AudioFocusPort {
    fun requestExclusiveFocus(): Boolean

    fun abandonExclusiveFocus()

    fun requestDuckFocus(): Boolean

    fun abandonDuckFocus()
}

/** Thin abstraction over [Navigator] audio guidance APIs for offline JVM testing. */
interface NavigatorAudioPort {
    val identityToken: Any

    fun setAudioGuidanceSettings(settings: AudioGuidanceSettings)

    fun addAudioGuidancePlaybackListener(listener: Navigator.AudioGuidancePlaybackListener)

    fun removeAudioGuidancePlaybackListener(listener: Navigator.AudioGuidancePlaybackListener)

    companion object {
        fun from(navigator: Navigator): NavigatorAudioPort =
            object : NavigatorAudioPort {
                override val identityToken: Any = navigator

                override fun setAudioGuidanceSettings(settings: AudioGuidanceSettings) {
                    navigator.setAudioGuidanceSettings(settings)
                }

                override fun addAudioGuidancePlaybackListener(
                    listener: Navigator.AudioGuidancePlaybackListener
                ) {
                    navigator.addAudioGuidancePlaybackListener(listener)
                }

                override fun removeAudioGuidancePlaybackListener(
                    listener: Navigator.AudioGuidancePlaybackListener
                ) {
                    navigator.removeAudioGuidancePlaybackListener(listener)
                }
            }
    }
}

/**
 * Coordinates push-to-talk speech recognition, remote agent queries, TTS playback, audio focus
 * ducking, and yielding to turn-by-turn navigation voice guidance.
 */
class VoiceAssistantController(
    private val coroutineScope: CoroutineScope,
    private val queryHandler: suspend (String) -> String,
    private val hasRecordAudioPermission: () -> Boolean,
    private val speechRecognizerFactory: () -> SpeechRecognizerPort?,
    private val ttsPort: TextToSpeechPort,
    private val audioFocusPort: AudioFocusPort,
    private val postToMainThread: (() -> Unit) -> Unit,
    private val onStateChanged: (State) -> Unit = {},
    private val onAnswerReady: (String) -> Unit = {},
    private val onRequestRecordAudioPermission: () -> Unit = {},
    private val onListeningError: (Int) -> Unit = {},
    private val languageTagProvider: () -> String = { Locale.getDefault().toLanguageTag() },
    initialAudioSettings: AudioGuidanceSettings = defaultAudioGuidanceSettings(),
) : DefaultLifecycleObserver {

    constructor(
        context: Context,
        coroutineScope: CoroutineScope,
        queryHandler: suspend (String) -> String,
        onStateChanged: (State) -> Unit = {},
        onAnswerReady: (String) -> Unit = {},
        onRequestRecordAudioPermission: () -> Unit = {},
        onListeningError: (Int) -> Unit = {},
    ) : this(
        coroutineScope = coroutineScope,
        queryHandler = queryHandler,
        hasRecordAudioPermission = {
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        },
        speechRecognizerFactory = { AndroidSpeechRecognizerPort.createIfAvailable(context) },
        ttsPort = AndroidTextToSpeechPort(context),
        audioFocusPort = AndroidAudioFocusPort(context),
        postToMainThread = createAndroidMainPoster(),
        onStateChanged = onStateChanged,
        onAnswerReady = onAnswerReady,
        onRequestRecordAudioPermission = onRequestRecordAudioPermission,
        onListeningError = onListeningError,
    )

    enum class State {
        IDLE,
        LISTENING,
        THINKING,
        SPEAKING;

        /** Only LISTENING mutes turn-by-turn voice guidance so the mic hears the driver cleanly. */
        val mutesGuidance: Boolean
            get() = this == LISTENING
    }

    private var _state: State = State.IDLE
    val state: State
        get() = _state

    var baselineAudioSettings: AudioGuidanceSettings = initialAudioSettings
        private set

    private var attachedNavigator: NavigatorAudioPort? = null
    private var registeredNavigator: NavigatorAudioPort? = null
    private var isGuidancePlaying: Boolean = false
    private var pendingAnswer: String? = null

    private var speechRecognizer: SpeechRecognizerPort? = null
    private var activeQueryJob: Job? = null

    private var utteranceSequence: Long = 0L
    private var currentUtteranceId: String? = null
    private var destroyed: Boolean = false

    private val playbackListener =
        Navigator.AudioGuidancePlaybackListener { isPlaying ->
            postToMainThread { handleGuidancePlaybackChanged(isPlaying) }
        }

    private val speechCallbacks =
        object : SpeechRecognitionCallbacks {
            override fun onTranscript(transcript: String?) {
                if (_state != State.LISTENING) return
                val trimmed = transcript?.trim()
                if (trimmed.isNullOrEmpty()) {
                    transitionTo(State.IDLE)
                } else {
                    submitQuery(trimmed)
                }
            }

            override fun onError(errorCode: Int) {
                if (_state != State.LISTENING) return
                transitionTo(State.IDLE)
                if (errorCode != SpeechRecognizer.ERROR_CLIENT) {
                    onListeningError(errorCode)
                }
            }
        }

    init {
        ttsPort.setOnUtteranceFinished { utteranceId ->
            postToMainThread { handleUtteranceFinished(utteranceId) }
        }
    }

    fun attachNavigator(navigator: Navigator?) {
        attachNavigatorPort(navigator?.let(NavigatorAudioPort::from))
    }

    fun attachNavigatorPort(port: NavigatorAudioPort?) {
        attachedNavigator = port
        registerAudioGuidanceListenerIfNeeded()
    }

    /**
     * Re-registers [Navigator.AudioGuidancePlaybackListener] whenever the underlying [Navigator]
     * reference changes, and speaks any held answer immediately if no navigator is attached.
     */
    fun registerAudioGuidanceListenerIfNeeded() {
        val current = attachedNavigator
        val registered = registeredNavigator
        if (current?.identityToken !== registered?.identityToken) {
            registered?.removeAudioGuidancePlaybackListener(playbackListener)
            isGuidancePlaying = false
            registeredNavigator = current
            current?.addAudioGuidancePlaybackListener(playbackListener)
        }
        if (current == null && pendingAnswer != null && _state == State.SPEAKING) {
            isGuidancePlaying = false
            speakPendingAnswer()
        }
    }

    /**
     * Syncs our locally tracked baseline [AudioGuidanceSettings] whenever the NavSDK
     * `setGuidanceAudioMode` tool succeeds (since [Navigator] exposes no getter).
     */
    fun syncGuidanceAudioSettings(mode: String?, volume: String?) {
        val builder = baselineAudioSettings.toBuilder()
        when (mode?.uppercase(Locale.ROOT)) {
            "NORMAL", "VOICE_ALERTS_AND_GUIDANCE" ->
                builder.setGuidanceMode(GuidanceMode.VOICE_ALERTS_AND_GUIDANCE)
            "ALERTS_ONLY", "VOICE_ALERTS_ONLY" ->
                builder.setGuidanceMode(GuidanceMode.VOICE_ALERTS_ONLY)
            "MUTED", "SILENT" ->
                builder.setGuidanceMode(GuidanceMode.SILENT)
        }
        when (volume?.uppercase(Locale.ROOT)) {
            "LOW" -> builder.setVolumeLevel(VolumeLevel.LOW)
            "NORMAL" -> builder.setVolumeLevel(VolumeLevel.NORMAL)
            "HIGH" -> builder.setVolumeLevel(VolumeLevel.HIGH)
        }
        baselineAudioSettings = builder.build()
    }

    fun onButtonTapped() {
        if (destroyed) return
        registerAudioGuidanceListenerIfNeeded()
        when (_state) {
            State.IDLE -> startListeningOrRequestPermission()
            State.LISTENING -> cancelListening()
            State.THINKING -> Unit // Ignore taps while a request is in flight.
            State.SPEAKING -> {
                // Barge-in: interrupt current TTS or held answer and immediately listen.
                stopSpeakingInternal()
                startListeningOrRequestPermission()
            }
        }
    }

    /** Runs a typed or scripted query (such as a debug adb broadcast). */
    fun ask(query: String) {
        if (destroyed) return
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return

        if (_state == State.LISTENING) {
            speechRecognizer?.cancel()
        } else if (_state == State.SPEAKING) {
            stopSpeakingInternal()
        }
        submitQuery(trimmed)
    }

    private fun startListeningOrRequestPermission() {
        if (!hasRecordAudioPermission()) {
            transitionTo(State.IDLE)
            onRequestRecordAudioPermission()
            return
        }
        val recognizer = ensureSpeechRecognizer()
        if (recognizer == null) {
            transitionTo(State.IDLE)
            onListeningError(SpeechRecognizer.ERROR_CLIENT)
            return
        }

        transitionTo(State.LISTENING)
        recognizer.startListening(languageTagProvider())
    }

    private fun cancelListening() {
        speechRecognizer?.cancel()
        transitionTo(State.IDLE)
    }

    private fun submitQuery(query: String) {
        activeQueryJob?.cancel()
        transitionTo(State.THINKING)
        activeQueryJob =
            coroutineScope.launch {
                val answer =
                    try {
                        queryHandler(query)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        RemoteAgentClient.GENERIC_ERROR_FALLBACK
                    }
                if (!destroyed) {
                    deliverAnswer(answer)
                }
            }
    }

    private fun deliverAnswer(answer: String) {
        pendingAnswer = answer
        onAnswerReady(answer)

        val navigator = registeredNavigator
        if (navigator != null && isGuidancePlaying) {
            // Yield until NavSDK finishes audible turn-by-turn playback.
            transitionTo(State.SPEAKING)
            return
        }
        speakPendingAnswer()
    }

    private fun speakPendingAnswer() {
        val answer = pendingAnswer ?: return
        transitionTo(State.SPEAKING)
        audioFocusPort.requestDuckFocus()

        val utteranceId = "nav-assistant-${++utteranceSequence}"
        currentUtteranceId = utteranceId
        val result = ttsPort.speak(answer, utteranceId)
        if (result != TextToSpeech.SUCCESS) {
            currentUtteranceId = null
            pendingAnswer = null
            audioFocusPort.abandonDuckFocus()
            transitionTo(State.IDLE)
        }
    }

    private fun handleGuidancePlaybackChanged(isPlaying: Boolean) {
        isGuidancePlaying = isPlaying
        if (isPlaying) {
            if (_state == State.SPEAKING && currentUtteranceId != null) {
                // Stop active TTS but keep pendingAnswer so it replays once guidance ends.
                currentUtteranceId = null
                ttsPort.stop()
                audioFocusPort.abandonDuckFocus()
            }
        } else if (pendingAnswer != null && (_state == State.SPEAKING || _state == State.THINKING)) {
            speakPendingAnswer()
        }
    }

    private fun handleUtteranceFinished(utteranceId: String?) {
        if (utteranceId == null || utteranceId != currentUtteranceId) return
        if (_state == State.THINKING || _state == State.SPEAKING) {
            currentUtteranceId = null
            pendingAnswer = null
            audioFocusPort.abandonDuckFocus()
            transitionTo(State.IDLE)
        }
    }

    private fun stopSpeakingInternal() {
        currentUtteranceId = null
        pendingAnswer = null
        ttsPort.stop()
        audioFocusPort.abandonDuckFocus()
    }

    private fun ensureSpeechRecognizer(): SpeechRecognizerPort? {
        speechRecognizer?.let { return it }
        val created = speechRecognizerFactory() ?: return null
        created.setCallbacks(speechCallbacks)
        speechRecognizer = created
        return created
    }

    private fun transitionTo(newState: State) {
        val previous = _state
        if (previous == newState) return

        val wasMuting = previous.mutesGuidance
        val willMute = newState.mutesGuidance
        _state = newState

        if (!wasMuting && willMute) {
            audioFocusPort.requestExclusiveFocus()
            val mutedSettings =
                baselineAudioSettings.toBuilder().setGuidanceMode(GuidanceMode.SILENT).build()
            attachedNavigator?.setAudioGuidanceSettings(mutedSettings)
        } else if (wasMuting && !willMute) {
            attachedNavigator?.setAudioGuidanceSettings(baselineAudioSettings)
            audioFocusPort.abandonExclusiveFocus()
        }

        onStateChanged(newState)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        destroy()
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true

        activeQueryJob?.cancel()
        activeQueryJob = null

        val wasMuting = _state.mutesGuidance
        _state = State.IDLE
        currentUtteranceId = null
        pendingAnswer = null

        if (wasMuting) {
            attachedNavigator?.setAudioGuidanceSettings(baselineAudioSettings)
            audioFocusPort.abandonExclusiveFocus()
        }
        audioFocusPort.abandonDuckFocus()

        speechRecognizer?.cancel()
        speechRecognizer?.destroy()
        speechRecognizer = null

        ttsPort.stop()
        ttsPort.shutdown()

        registeredNavigator?.removeAudioGuidancePlaybackListener(playbackListener)
        registeredNavigator = null
        attachedNavigator = null
    }

    companion object {
        fun defaultAudioGuidanceSettings(): AudioGuidanceSettings =
            AudioGuidanceSettings.builder()
                .setGuidanceMode(GuidanceMode.VOICE_ALERTS_AND_GUIDANCE)
                .setVolumeLevel(VolumeLevel.NORMAL)
                .build()

        private fun createAndroidMainPoster(): (() -> Unit) -> Unit {
            val handler = Handler(Looper.getMainLooper())
            return { block ->
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    block()
                } else {
                    handler.post(block)
                }
            }
        }
    }
}

private class AndroidSpeechRecognizerPort(
    private val delegate: SpeechRecognizer,
) : SpeechRecognizerPort {
    override fun setCallbacks(callbacks: SpeechRecognitionCallbacks) {
        delegate.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit

                override fun onBeginningOfSpeech() = Unit

                override fun onRmsChanged(rmsdB: Float) = Unit

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() = Unit

                override fun onError(error: Int) {
                    callbacks.onError(error)
                }

                override fun onResults(results: Bundle?) {
                    val transcript =
                        results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull { it.isNotBlank() }
                    callbacks.onTranscript(transcript)
                }

                override fun onPartialResults(partialResults: Bundle?) = Unit

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            }
        )
    }

    override fun startListening(languageTag: String) {
        val intent =
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            }
        delegate.startListening(intent)
    }

    override fun cancel() {
        delegate.cancel()
    }

    override fun destroy() {
        delegate.destroy()
    }

    companion object {
        fun createIfAvailable(context: Context): SpeechRecognizerPort? =
            if (SpeechRecognizer.isRecognitionAvailable(context)) {
                AndroidSpeechRecognizerPort(SpeechRecognizer.createSpeechRecognizer(context))
            } else {
                null
            }
    }
}

private class AndroidTextToSpeechPort(context: Context) : TextToSpeechPort {
    @Volatile private var ready = false
    private val tts: TextToSpeech =
        TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                tts.language = Locale.getDefault()
            }
        }

    override fun setOnUtteranceFinished(listener: (utteranceId: String?) -> Unit) {
        tts.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onDone(utteranceId: String?) {
                    listener(utteranceId)
                }

                @Deprecated("Deprecated in Android API; handled alongside onError(String, Int).")
                override fun onError(utteranceId: String?) {
                    listener(utteranceId)
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    listener(utteranceId)
                }
            }
        )
    }

    override fun speak(text: String, utteranceId: String): Int {
        if (!ready) return TextToSpeech.ERROR
        return tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    override fun stop() {
        tts.stop()
    }

    override fun shutdown() {
        ready = false
        tts.shutdown()
    }
}

@Suppress("DEPRECATION")
private class AndroidAudioFocusPort(context: Context) : AudioFocusPort {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { }

    private var exclusiveRequest: AudioFocusRequest? = null
    private var duckRequest: AudioFocusRequest? = null

    override fun requestExclusiveFocus(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request =
                AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(focusChangeListener)
                    .build()
            exclusiveRequest = request
            audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            audioManager.requestAudioFocus(
                focusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE,
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    override fun abandonExclusiveFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            exclusiveRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            exclusiveRequest = null
        } else {
            audioManager.abandonAudioFocus(focusChangeListener)
        }
    }

    override fun requestDuckFocus(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request =
                AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(focusChangeListener)
                    .build()
            duckRequest = request
            audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            audioManager.requestAudioFocus(
                focusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    override fun abandonDuckFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            duckRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            duckRequest = null
        } else {
            audioManager.abandonAudioFocus(focusChangeListener)
        }
    }
}
