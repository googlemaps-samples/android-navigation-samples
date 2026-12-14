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
import kotlinx.coroutines.delay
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

    fun stopListening()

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
    fun setOnAudioFocusChangeListener(listener: ((Int) -> Unit)?) = Unit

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
    coroutineScope: CoroutineScope,
    queryHandler: suspend (String) -> String,
    private val hasRecordAudioPermission: () -> Boolean,
    private val speechRecognizerFactory: () -> SpeechRecognizerPort?,
    private val ttsPort: TextToSpeechPort,
    private val audioFocusPort: AudioFocusPort,
    private val postToMainThread: (() -> Unit) -> Unit,
    onStateChanged: (State) -> Unit = {},
    onAnswerReady: (String) -> Unit = {},
    onRequestRecordAudioPermission: () -> Unit = {},
    onListeningError: (Int) -> Unit = {},
    private val languageTagProvider: () -> String = { Locale.getDefault().toLanguageTag() },
    initialAudioSettings: AudioGuidanceSettings = defaultAudioGuidanceSettings(),
    clearPendingMainPosts: () -> Unit = {},
    private val listeningTimeoutMillis: Long = DEFAULT_LISTENING_TIMEOUT_MILLIS,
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
        appContext = context.applicationContext,
        mainHandler = Handler(Looper.getMainLooper()),
        coroutineScope = coroutineScope,
        queryHandler = queryHandler,
        onStateChanged = onStateChanged,
        onAnswerReady = onAnswerReady,
        onRequestRecordAudioPermission = onRequestRecordAudioPermission,
        onListeningError = onListeningError,
    )

    private constructor(
        appContext: Context,
        mainHandler: Handler,
        coroutineScope: CoroutineScope,
        queryHandler: suspend (String) -> String,
        onStateChanged: (State) -> Unit,
        onAnswerReady: (String) -> Unit,
        onRequestRecordAudioPermission: () -> Unit,
        onListeningError: (Int) -> Unit,
    ) : this(
        coroutineScope = coroutineScope,
        queryHandler = queryHandler,
        hasRecordAudioPermission = createPermissionChecker(appContext),
        speechRecognizerFactory = createSpeechRecognizerFactory(appContext),
        ttsPort = AndroidTextToSpeechPort(appContext),
        audioFocusPort = AndroidAudioFocusPort(appContext),
        postToMainThread = createAndroidMainPoster(mainHandler),
        onStateChanged = onStateChanged,
        onAnswerReady = onAnswerReady,
        onRequestRecordAudioPermission = onRequestRecordAudioPermission,
        onListeningError = onListeningError,
        clearPendingMainPosts = createMainPosterCleaner(mainHandler),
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

    // Activity-scoped references cleared in destroy() so retaining this controller can never leak
    // the hosting Activity. Named distinctly from constructor params so property initializers
    // (such as speechCallbacks) never accidentally capture constructor parameters.
    private var activeCoroutineScope: CoroutineScope? = coroutineScope
    private var activeQueryHandler: (suspend (String) -> String)? = queryHandler
    private var onStateChangedCallback: ((State) -> Unit)? = onStateChanged
    private var onAnswerReadyCallback: ((String) -> Unit)? = onAnswerReady
    private var onRequestRecordAudioPermissionCallback: (() -> Unit)? =
        onRequestRecordAudioPermission
    private var onListeningErrorCallback: ((Int) -> Unit)? = onListeningError
    private var clearPendingMainPostsCallback: (() -> Unit)? = clearPendingMainPosts

    private var _state: State = State.IDLE
    val state: State
        get() = _state

    var baselineAudioSettings: AudioGuidanceSettings = initialAudioSettings
        private set

    private var attachedNavigator: NavigatorAudioPort? = null
    private var registeredNavigator: NavigatorAudioPort? = null
    private var isGuidancePlaying: Boolean = false
    private var pendingAnswer: String? = null
    private var holdsExclusiveFocus: Boolean = false
    private var pausedForTransientAudioFocusLoss: Boolean = false
    private var stopListeningRequested: Boolean = false

    private var speechRecognizer: SpeechRecognizerPort? = null
    private var activeQueryJob: Job? = null
    private var listeningTimeoutJob: Job? = null

    private var utteranceSequence: Long = 0L
    private var currentUtteranceId: String? = null
    private var destroyed: Boolean = false

    private val playbackListener =
        Navigator.AudioGuidancePlaybackListener { isPlaying ->
            if (!destroyed) {
                postToMainThread { handleGuidancePlaybackChanged(isPlaying) }
            }
        }

    private val speechCallbacks =
        object : SpeechRecognitionCallbacks {
            override fun onTranscript(transcript: String?) {
                if (destroyed || _state != State.LISTENING) return
                val trimmed = transcript?.trim()
                if (trimmed.isNullOrEmpty()) {
                    transitionTo(State.IDLE)
                } else {
                    submitQuery(trimmed)
                }
            }

            override fun onError(errorCode: Int) {
                if (destroyed || _state != State.LISTENING) return
                transitionTo(State.IDLE)
                if (errorCode != SpeechRecognizer.ERROR_CLIENT) {
                    onListeningErrorCallback?.invoke(errorCode)
                }
            }
        }

    init {
        ttsPort.setOnUtteranceFinished { utteranceId ->
            if (!destroyed) {
                postToMainThread { handleUtteranceFinished(utteranceId) }
            }
        }
        audioFocusPort.setOnAudioFocusChangeListener { focusChange ->
            if (!destroyed) {
                postToMainThread { handleAudioFocusChanged(focusChange) }
            }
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
        if (
            current == null &&
                pendingAnswer != null &&
                _state == State.SPEAKING &&
                currentUtteranceId == null &&
                !pausedForTransientAudioFocusLoss
        ) {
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
            State.LISTENING -> {
                if (!stopListeningRequested) {
                    // First tap ends capture cleanly and submits already-spoken audio.
                    stopListeningRequested = true
                    speechRecognizer?.stopListening()
                    startListeningWatchdog(
                        minOf(listeningTimeoutMillis, FINALIZE_LISTENING_TIMEOUT_MILLIS)
                    )
                } else {
                    // Second tap cancels immediately if recognition has not returned yet.
                    cancelListening()
                }
            }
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
            onRequestRecordAudioPermissionCallback?.invoke()
            return
        }
        val recognizer = ensureSpeechRecognizer()
        if (recognizer == null) {
            transitionTo(State.IDLE)
            onListeningErrorCallback?.invoke(SpeechRecognizer.ERROR_CLIENT)
            return
        }
        if (!audioFocusPort.requestExclusiveFocus()) {
            transitionTo(State.IDLE)
            onListeningErrorCallback?.invoke(SpeechRecognizer.ERROR_AUDIO)
            return
        }

        holdsExclusiveFocus = true
        stopListeningRequested = false
        transitionTo(State.LISTENING)
        startListeningWatchdog(listeningTimeoutMillis)
        recognizer.startListening(languageTagProvider())
    }

    private fun startListeningWatchdog(timeoutMillis: Long) {
        listeningTimeoutJob?.cancel()
        listeningTimeoutJob = null
        if (timeoutMillis <= 0L) return
        listeningTimeoutJob =
            activeCoroutineScope?.launch {
                delay(timeoutMillis)
                if (!destroyed && _state == State.LISTENING) {
                    cancelListening()
                    onListeningErrorCallback?.invoke(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                }
            }
    }

    private fun cancelListening() {
        speechRecognizer?.cancel()
        transitionTo(State.IDLE)
    }

    private fun submitQuery(query: String) {
        val scope = activeCoroutineScope ?: return
        val handler = activeQueryHandler ?: return
        activeQueryJob?.cancel()
        transitionTo(State.THINKING)
        activeQueryJob =
            scope.launch {
                val answer =
                    try {
                        handler(query)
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
        if (destroyed) return
        pendingAnswer = answer
        onAnswerReadyCallback?.invoke(answer)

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
        if (!audioFocusPort.requestDuckFocus()) {
            // Do not speak over an active call or denied audio focus; keep the text on screen.
            currentUtteranceId = null
            pendingAnswer = null
            pausedForTransientAudioFocusLoss = false
            transitionTo(State.IDLE)
            return
        }
        pausedForTransientAudioFocusLoss = false
        transitionTo(State.SPEAKING)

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
        if (destroyed) return
        isGuidancePlaying = isPlaying
        if (isPlaying) {
            if (_state == State.SPEAKING && currentUtteranceId != null) {
                // Stop active TTS but keep pendingAnswer so it replays once guidance ends.
                currentUtteranceId = null
                ttsPort.stop()
                audioFocusPort.abandonDuckFocus()
            }
        } else if (
            pendingAnswer != null &&
                _state == State.SPEAKING &&
                currentUtteranceId == null &&
                !pausedForTransientAudioFocusLoss
        ) {
            speakPendingAnswer()
        }
    }

    private fun handleAudioFocusChanged(focusChange: Int) {
        if (destroyed) return
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                if (_state == State.LISTENING) {
                    cancelListening()
                } else if (_state == State.SPEAKING) {
                    stopSpeakingInternal()
                    transitionTo(State.IDLE)
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                // While LISTENING, Android's out-of-process SpeechRecognizer requests transient
                // exclusive focus as soon as startListening() begins, which triggers
                // AUDIOFOCUS_LOSS_TRANSIENT on our exclusive focus request. Ignore it here so we do
                // not cancel our own recognition session (real mic interruptions such as incoming
                // calls terminate SpeechRecognizer via RecognitionListener.onError, and the
                // listening watchdog bounds any hang).
                if (_state == State.SPEAKING && currentUtteranceId != null) {
                    // Pause active TTS until transient focus loss (such as a call) finishes.
                    currentUtteranceId = null
                    ttsPort.stop()
                    pausedForTransientAudioFocusLoss = true
                }
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                if (
                    pausedForTransientAudioFocusLoss &&
                        _state == State.SPEAKING &&
                        pendingAnswer != null
                ) {
                    pausedForTransientAudioFocusLoss = false
                    if (!isGuidancePlaying && currentUtteranceId == null) {
                        speakPendingAnswer()
                    }
                }
            }
        }
    }

    private fun handleUtteranceFinished(utteranceId: String?) {
        if (destroyed) return
        if (utteranceId == null || utteranceId != currentUtteranceId) return
        if (_state == State.SPEAKING) {
            currentUtteranceId = null
            pendingAnswer = null
            pausedForTransientAudioFocusLoss = false
            audioFocusPort.abandonDuckFocus()
            transitionTo(State.IDLE)
        }
    }

    private fun stopSpeakingInternal() {
        currentUtteranceId = null
        pendingAnswer = null
        pausedForTransientAudioFocusLoss = false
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
            val mutedSettings =
                baselineAudioSettings.toBuilder().setGuidanceMode(GuidanceMode.SILENT).build()
            attachedNavigator?.setAudioGuidanceSettings(mutedSettings)
        } else if (wasMuting && !willMute) {
            listeningTimeoutJob?.cancel()
            listeningTimeoutJob = null
            stopListeningRequested = false
            attachedNavigator?.setAudioGuidanceSettings(baselineAudioSettings)
            if (holdsExclusiveFocus) {
                holdsExclusiveFocus = false
                audioFocusPort.abandonExclusiveFocus()
            }
        }

        onStateChangedCallback?.invoke(newState)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        destroy()
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true

        clearPendingMainPostsCallback?.invoke()
        clearPendingMainPostsCallback = null

        activeQueryJob?.cancel()
        activeQueryJob = null
        listeningTimeoutJob?.cancel()
        listeningTimeoutJob = null

        val wasMuting = _state.mutesGuidance
        _state = State.IDLE
        currentUtteranceId = null
        pendingAnswer = null
        pausedForTransientAudioFocusLoss = false
        stopListeningRequested = false

        audioFocusPort.setOnAudioFocusChangeListener(null)
        if (wasMuting) {
            attachedNavigator?.setAudioGuidanceSettings(baselineAudioSettings)
        }
        if (holdsExclusiveFocus) {
            holdsExclusiveFocus = false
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

        activeCoroutineScope = null
        activeQueryHandler = null
        onStateChangedCallback = null
        onAnswerReadyCallback = null
        onRequestRecordAudioPermissionCallback = null
        onListeningErrorCallback = null
    }

    companion object {
        private const val DEFAULT_LISTENING_TIMEOUT_MILLIS = 12_000L
        private const val FINALIZE_LISTENING_TIMEOUT_MILLIS = 4_000L

        fun defaultAudioGuidanceSettings(): AudioGuidanceSettings =
            AudioGuidanceSettings.builder()
                .setGuidanceMode(GuidanceMode.VOICE_ALERTS_AND_GUIDANCE)
                .setVolumeLevel(VolumeLevel.NORMAL)
                .build()

        private fun createAndroidMainPoster(handler: Handler): (() -> Unit) -> Unit = { block ->
            if (Looper.myLooper() == Looper.getMainLooper()) {
                block()
            } else {
                handler.post(block)
            }
        }

        private fun createMainPosterCleaner(handler: Handler): () -> Unit = {
            handler.removeCallbacksAndMessages(null)
        }

        private fun createPermissionChecker(appContext: Context): () -> Boolean = {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        }

        private fun createSpeechRecognizerFactory(appContext: Context): () -> SpeechRecognizerPort? = {
            AndroidSpeechRecognizerPort.createIfAvailable(appContext)
        }
    }
}

private class AndroidSpeechRecognizerPort(
    private val delegate: SpeechRecognizer,
) : SpeechRecognizerPort {
    @Volatile private var activeCallbacks: SpeechRecognitionCallbacks? = null

    override fun setCallbacks(callbacks: SpeechRecognitionCallbacks) {
        activeCallbacks = callbacks
        delegate.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit

                override fun onBeginningOfSpeech() = Unit

                override fun onRmsChanged(rmsdB: Float) = Unit

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() = Unit

                override fun onError(error: Int) {
                    activeCallbacks?.onError(error)
                }

                override fun onResults(results: Bundle?) {
                    val transcript =
                        results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull { it.isNotBlank() }
                    activeCallbacks?.onTranscript(transcript)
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

    override fun stopListening() {
        delegate.stopListening()
    }

    override fun cancel() {
        delegate.cancel()
    }

    override fun destroy() {
        activeCallbacks = null
        delegate.setRecognitionListener(null)
        delegate.destroy()
    }

    companion object {
        fun createIfAvailable(context: Context): SpeechRecognizerPort? {
            val appContext = context.applicationContext
            return if (SpeechRecognizer.isRecognitionAvailable(appContext)) {
                AndroidSpeechRecognizerPort(SpeechRecognizer.createSpeechRecognizer(appContext))
            } else {
                null
            }
        }
    }
}

private fun createAssistantAudioAttributes(): AudioAttributes =
    AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

private class AndroidTextToSpeechPort(context: Context) : TextToSpeechPort {
    @Volatile private var initialized = false
    @Volatile private var ready = false
    @Volatile private var isShutdown = false
    @Volatile private var pendingUtterance: Pair<String, String>? = null
    @Volatile private var utteranceListener: ((String?) -> Unit)? = null
    private var tts: TextToSpeech? = null

    init {
        tts =
            TextToSpeech(context.applicationContext) { status ->
                if (isShutdown) return@TextToSpeech
                val succeeded = status == TextToSpeech.SUCCESS
                if (succeeded) {
                    tts?.setAudioAttributes(createAssistantAudioAttributes())
                    tts?.language = Locale.getDefault()
                }
                ready = succeeded
                initialized = true

                val pending = pendingUtterance
                pendingUtterance = null
                if (pending != null) {
                    val result =
                        if (succeeded) {
                            tts?.speak(
                                pending.first,
                                TextToSpeech.QUEUE_FLUSH,
                                null,
                                pending.second,
                            ) ?: TextToSpeech.ERROR
                        } else {
                            TextToSpeech.ERROR
                        }
                    if (result != TextToSpeech.SUCCESS) {
                        utteranceListener?.invoke(pending.second)
                    }
                }
            }
    }

    override fun setOnUtteranceFinished(listener: (utteranceId: String?) -> Unit) {
        utteranceListener = listener
        tts?.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onDone(utteranceId: String?) {
                    utteranceListener?.invoke(utteranceId)
                }

                @Deprecated("Deprecated in Android API; handled alongside onError(String, Int).")
                override fun onError(utteranceId: String?) {
                    utteranceListener?.invoke(utteranceId)
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    utteranceListener?.invoke(utteranceId)
                }
            }
        )
    }

    override fun speak(text: String, utteranceId: String): Int {
        if (isShutdown) return TextToSpeech.ERROR
        if (!initialized) {
            pendingUtterance = text to utteranceId
            return TextToSpeech.SUCCESS
        }
        if (!ready) return TextToSpeech.ERROR
        return tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId) ?: TextToSpeech.ERROR
    }

    override fun stop() {
        pendingUtterance = null
        tts?.stop()
    }

    override fun shutdown() {
        isShutdown = true
        ready = false
        pendingUtterance = null
        utteranceListener = null
        val engine = tts ?: return
        tts = null
        engine.setOnUtteranceProgressListener(null)
        engine.shutdown()
    }
}

@Suppress("DEPRECATION")
private class AndroidAudioFocusPort(context: Context) : AudioFocusPort {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    @Volatile private var onFocusChangeListener: ((Int) -> Unit)? = null
    private val focusChangeListener =
        AudioManager.OnAudioFocusChangeListener { focusChange ->
            onFocusChangeListener?.invoke(focusChange)
        }

    private var exclusiveRequest: AudioFocusRequest? = null
    private var duckRequest: AudioFocusRequest? = null

    override fun setOnAudioFocusChangeListener(listener: ((Int) -> Unit)?) {
        onFocusChangeListener = listener
    }

    override fun requestExclusiveFocus(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request =
                AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(createAssistantAudioAttributes())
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
                    .setAudioAttributes(createAssistantAudioAttributes())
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
