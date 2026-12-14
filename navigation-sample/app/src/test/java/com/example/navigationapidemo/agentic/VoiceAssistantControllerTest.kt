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

import android.media.AudioManager
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.example.navigationapidemo.agentic.VoiceAssistantController.State
import com.google.android.libraries.navigation.AudioGuidanceSettings
import com.google.android.libraries.navigation.AudioGuidanceSettings.GuidanceMode
import com.google.android.libraries.navigation.AudioGuidanceSettings.VolumeLevel
import com.google.android.libraries.navigation.Navigator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceAssistantControllerTest {

    @Test
    fun fullVoiceLifecycleMutesOnlyWhileListeningSyncsBaselineAndManagesAudioFocus() {
        val testScope = TestScope(StandardTestDispatcher())
        val recognizer = FakeSpeechRecognizerPort()
        val tts = FakeTextToSpeechPort()
        val audioFocus = FakeAudioFocusPort()
        val navPort = FakeNavigatorAudioPort()
        val states = mutableListOf<State>()
        val pendingReply = CompletableDeferred<String>()

        val controller =
            VoiceAssistantController(
                coroutineScope = testScope,
                queryHandler = { pendingReply.await() },
                hasRecordAudioPermission = { true },
                speechRecognizerFactory = { recognizer },
                ttsPort = tts,
                audioFocusPort = audioFocus,
                postToMainThread = { it() },
                onStateChanged = states::add,
                languageTagProvider = { "en-US" },
            )
        controller.attachNavigatorPort(navPort)

        // Sync baseline audio mode via setGuidanceAudioMode before listening.
        controller.syncGuidanceAudioSettings("ALERTS_ONLY", "LOW")

        // Tap -> LISTENING: exclusive audio focus + SILENT guidance.
        controller.onButtonTapped()
        assertEquals(State.LISTENING, controller.state)
        assertEquals(1, audioFocus.exclusiveRequests)
        assertEquals(GuidanceMode.SILENT, navPort.appliedSettings.last().guidanceMode)

        // Deliver speech transcript -> THINKING: restores synced ALERTS_ONLY/LOW baseline + abandons exclusive focus.
        recognizer.emitResults("How far is my stop?")
        assertEquals(State.THINKING, controller.state)
        assertEquals(1, audioFocus.exclusiveAbandons)
        assertEquals(GuidanceMode.VOICE_ALERTS_ONLY, navPort.appliedSettings.last().guidanceMode)
        assertEquals(VolumeLevel.LOW, navPort.appliedSettings.last().volumeLevel)

        // Late STT callback after leaving LISTENING must be ignored.
        recognizer.emitError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals(State.THINKING, controller.state)

        // Tap during THINKING must be ignored.
        controller.onButtonTapped()
        assertEquals(State.THINKING, controller.state)

        // Resolve query -> SPEAKING: duck focus requested + TTS speaks.
        pendingReply.complete("You are 2 miles away.")
        testScope.advanceUntilIdle()
        assertEquals(State.SPEAKING, controller.state)
        assertEquals(1, audioFocus.duckRequests)
        assertEquals(listOf("You are 2 miles away."), tts.spokenTexts)

        // Stale utterance ID must be ignored.
        tts.emitFinished("stale-id")
        assertEquals(State.SPEAKING, controller.state)

        // Matching utterance ID -> IDLE + abandon duck focus.
        tts.emitFinished(tts.lastUtteranceId!!)
        assertEquals(State.IDLE, controller.state)
        assertEquals(1, audioFocus.duckAbandons)
        assertEquals(
            listOf(State.LISTENING, State.THINKING, State.SPEAKING, State.IDLE),
            states,
        )
    }

    @Test
    fun guidancePlaybackYieldsHoldsStopsAndReplaysAnswerAndBargeInInterrupts() {
        val testScope = TestScope(StandardTestDispatcher())
        val recognizer = FakeSpeechRecognizerPort()
        val tts = FakeTextToSpeechPort()
        val audioFocus = FakeAudioFocusPort()
        val navPort = FakeNavigatorAudioPort()

        val controller =
            VoiceAssistantController(
                coroutineScope = testScope,
                queryHandler = { "Turn left at the gate." },
                hasRecordAudioPermission = { true },
                speechRecognizerFactory = { recognizer },
                ttsPort = tts,
                audioFocusPort = audioFocus,
                postToMainThread = { it() },
                languageTagProvider = { "en-US" },
            )
        controller.attachNavigatorPort(navPort)

        // Guidance is playing when answer arrives -> hold TTS until guidance stops.
        navPort.emitGuidancePlaying(true)
        controller.ask("Where is the gate?")
        testScope.advanceUntilIdle()
        assertEquals(State.SPEAKING, controller.state)
        assertTrue("TTS must wait while guidance is playing", tts.spokenTexts.isEmpty())

        // Guidance finishes -> held answer speaks now!
        navPort.emitGuidancePlaying(false)
        assertEquals(listOf("Turn left at the gate."), tts.spokenTexts)

        // Guidance starts again mid-speech -> stop TTS, keep pendingAnswer, replay when false!
        navPort.emitGuidancePlaying(true)
        assertEquals(1, tts.stopCalls)
        assertEquals(State.SPEAKING, controller.state)
        navPort.emitGuidancePlaying(false)
        assertEquals(2, tts.spokenTexts.size)

        // Barge-in tap during SPEAKING stops TTS, clears pendingAnswer, and enters LISTENING.
        controller.onButtonTapped()
        assertEquals(State.LISTENING, controller.state)
        assertEquals(2, tts.stopCalls)

        // Guidance toggling after barge-in must NOT replay the interrupted answer.
        navPort.emitGuidancePlaying(true)
        navPort.emitGuidancePlaying(false)
        assertEquals(2, tts.spokenTexts.size)

        // First tap during LISTENING calls stopListening() to submit captured speech.
        controller.onButtonTapped()
        assertEquals(State.LISTENING, controller.state)
        assertEquals(1, recognizer.stopListeningCalls)
        assertEquals(0, recognizer.cancelCalls)

        // Second tap cancels listening immediately and returns to IDLE.
        controller.onButtonTapped()
        assertEquals(State.IDLE, controller.state)
        assertTrue(recognizer.cancelCalls >= 1)
    }

    @Test
    fun ttsFailureResetsToIdlePermissionCheckAndOnDestroyCleanup() {
        val testScope = TestScope(StandardTestDispatcher())
        val recognizer = FakeSpeechRecognizerPort()
        val tts = FakeTextToSpeechPort(speakResult = TextToSpeech.ERROR)
        val audioFocus = FakeAudioFocusPort()
        val navPort = FakeNavigatorAudioPort()
        var permissionRequested = 0
        var permissionGranted = false

        val controller =
            VoiceAssistantController(
                coroutineScope = testScope,
                queryHandler = { "Gate code is 1234." },
                hasRecordAudioPermission = { permissionGranted },
                speechRecognizerFactory = { recognizer },
                ttsPort = tts,
                audioFocusPort = audioFocus,
                postToMainThread = { it() },
                onRequestRecordAudioPermission = { permissionRequested++ },
                languageTagProvider = { "en-US" },
            )
        controller.attachNavigatorPort(navPort)

        // Without RECORD_AUDIO permission, tap requests permission and stays IDLE.
        controller.onButtonTapped()
        assertEquals(1, permissionRequested)
        assertEquals(State.IDLE, controller.state)

        // When tts.speak() returns ERROR, controller must abandon duck focus and reset to IDLE.
        controller.ask("Gate code?")
        testScope.advanceUntilIdle()
        assertEquals(State.IDLE, controller.state)
        assertEquals(1, audioFocus.duckRequests)
        assertEquals(1, audioFocus.duckAbandons)

        // Start listening, then trigger ON_DESTROY -> cleans up recognizer, TTS, listener, and restores guidance.
        permissionGranted = true
        controller.onButtonTapped()
        assertEquals(State.LISTENING, controller.state)

        val dummyOwner =
            object : LifecycleOwner {
                override val lifecycle: Lifecycle
                    get() = error("unused in direct onDestroy call")
            }
        controller.onDestroy(dummyOwner)

        assertEquals(State.IDLE, controller.state)
        assertTrue(recognizer.destroyed)
        assertTrue(tts.shutdownCalled)
        assertEquals(1, navPort.removedListeners)
        assertEquals(GuidanceMode.VOICE_ALERTS_AND_GUIDANCE, navPort.appliedSettings.last().guidanceMode)
        assertEquals(1, audioFocus.exclusiveAbandons)
    }

    @Test
    fun nullNavigatorSpeaksImmediatelyWithoutRestartingOnPeriodicReRegistration() {
        val testScope = TestScope(StandardTestDispatcher())
        val tts = FakeTextToSpeechPort()
        val controller =
            VoiceAssistantController(
                coroutineScope = testScope,
                queryHandler = { "Hello driver." },
                hasRecordAudioPermission = { true },
                speechRecognizerFactory = { FakeSpeechRecognizerPort() },
                ttsPort = tts,
                audioFocusPort = FakeAudioFocusPort(),
                postToMainThread = { it() },
                languageTagProvider = { "en-US" },
            )

        controller.ask("Hi")
        testScope.advanceUntilIdle()

        assertEquals(State.SPEAKING, controller.state)
        assertEquals(listOf("Hello driver."), tts.spokenTexts)

        // Periodic polling while TTS is already speaking must not restart the active utterance.
        controller.registerAudioGuidanceListenerIfNeeded()
        controller.registerAudioGuidanceListenerIfNeeded()
        assertEquals(1, tts.spokenTexts.size)
        assertFalse(tts.shutdownCalled)
    }

    @Test
    fun audioFocusDeniedAndFocusLossListenersAreHandledSafely() {
        val testScope = TestScope(StandardTestDispatcher())
        val recognizer = FakeSpeechRecognizerPort()
        val tts = FakeTextToSpeechPort()
        val audioFocus = FakeAudioFocusPort(grantExclusive = false, grantDuck = false)
        val navPort = FakeNavigatorAudioPort()
        val listeningErrors = mutableListOf<Int>()
        val deliveredAnswers = mutableListOf<String>()

        val controller =
            VoiceAssistantController(
                coroutineScope = testScope,
                queryHandler = { "Traffic is clear." },
                hasRecordAudioPermission = { true },
                speechRecognizerFactory = { recognizer },
                ttsPort = tts,
                audioFocusPort = audioFocus,
                postToMainThread = { it() },
                onAnswerReady = deliveredAnswers::add,
                onListeningError = listeningErrors::add,
                languageTagProvider = { "en-US" },
            )
        controller.attachNavigatorPort(navPort)

        // Denied exclusive focus: must not enter LISTENING or mute guidance.
        controller.onButtonTapped()
        assertEquals(State.IDLE, controller.state)
        assertTrue(navPort.appliedSettings.isEmpty())
        assertEquals(listOf(SpeechRecognizer.ERROR_AUDIO), listeningErrors)

        // Denied duck focus: keep text answer on screen, skip TTS, and return to IDLE.
        controller.ask("How is traffic?")
        testScope.advanceUntilIdle()
        assertEquals(listOf("Traffic is clear."), deliveredAnswers)
        assertTrue(tts.spokenTexts.isEmpty())
        assertEquals(State.IDLE, controller.state)

        // Grant focus and verify AUDIOFOCUS_LOSS_TRANSIENT pauses TTS and AUDIOFOCUS_GAIN replays it.
        audioFocus.grantDuck = true
        controller.ask("How is traffic?")
        testScope.advanceUntilIdle()
        assertEquals(State.SPEAKING, controller.state)
        assertEquals(1, tts.spokenTexts.size)

        audioFocus.emitFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(1, tts.stopCalls)
        assertEquals(State.SPEAKING, controller.state)

        audioFocus.emitFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(2, tts.spokenTexts.size)
        assertEquals(State.SPEAKING, controller.state)

        // Permanent AUDIOFOCUS_LOSS stops TTS and resets to IDLE.
        audioFocus.emitFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(2, tts.stopCalls)
        assertEquals(State.IDLE, controller.state)

        // While LISTENING, AUDIOFOCUS_LOSS_TRANSIENT (sent when SpeechRecognizer takes focus)
        // must NOT cancel recognition, whereas permanent AUDIOFOCUS_LOSS does cancel it.
        audioFocus.grantExclusive = true
        controller.onButtonTapped()
        assertEquals(State.LISTENING, controller.state)
        audioFocus.emitFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(State.LISTENING, controller.state)
        assertEquals(0, recognizer.cancelCalls)

        audioFocus.emitFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(State.IDLE, controller.state)
        assertEquals(1, recognizer.cancelCalls)
        assertEquals(
            GuidanceMode.VOICE_ALERTS_AND_GUIDANCE,
            navPort.appliedSettings.last().guidanceMode,
        )
    }

    @Test
    fun listeningWatchdogRecoversAndRestoresGuidanceWhenRecognizerHangs() {
        val testScope = TestScope(StandardTestDispatcher())
        val recognizer = FakeSpeechRecognizerPort()
        val tts = FakeTextToSpeechPort()
        val audioFocus = FakeAudioFocusPort()
        val navPort = FakeNavigatorAudioPort()
        val errors = mutableListOf<Int>()

        val controller =
            VoiceAssistantController(
                coroutineScope = testScope,
                queryHandler = { "Unused" },
                hasRecordAudioPermission = { true },
                speechRecognizerFactory = { recognizer },
                ttsPort = tts,
                audioFocusPort = audioFocus,
                postToMainThread = { it() },
                onListeningError = errors::add,
                listeningTimeoutMillis = 12_000L,
            )
        controller.attachNavigatorPort(navPort)

        controller.onButtonTapped()
        assertEquals(State.LISTENING, controller.state)
        assertEquals(GuidanceMode.SILENT, navPort.appliedSettings.last().guidanceMode)

        // Advance past the 12s watchdog timeout without any recognizer callbacks.
        testScope.advanceTimeBy(12_000L)
        testScope.runCurrent()

        assertEquals(State.IDLE, controller.state)
        assertEquals(1, recognizer.cancelCalls)
        assertEquals(1, audioFocus.exclusiveAbandons)
        assertEquals(
            GuidanceMode.VOICE_ALERTS_AND_GUIDANCE,
            navPort.appliedSettings.last().guidanceMode,
        )
        assertEquals(listOf(SpeechRecognizer.ERROR_SPEECH_TIMEOUT), errors)
    }

    @Test
    fun destroyClearsMainQueueAndIgnoresLateQueuedOrPortCallbacks() {
        val testScope = TestScope(StandardTestDispatcher())
        val recognizer = FakeSpeechRecognizerPort()
        val tts = FakeTextToSpeechPort()
        val audioFocus = FakeAudioFocusPort()
        val navPort = FakeNavigatorAudioPort()
        val queuedMainBlocks = mutableListOf<() -> Unit>()
        var queueCleared = 0
        var stateChangesAfterDestroy = 0
        var errorsAfterDestroy = 0
        var isDestroyed = false

        val controller =
            VoiceAssistantController(
                coroutineScope = testScope,
                queryHandler = { "Answer" },
                hasRecordAudioPermission = { true },
                speechRecognizerFactory = { recognizer },
                ttsPort = tts,
                audioFocusPort = audioFocus,
                postToMainThread = { queuedMainBlocks.add(it) },
                onStateChanged = { if (isDestroyed) stateChangesAfterDestroy++ },
                onListeningError = { if (isDestroyed) errorsAfterDestroy++ },
                clearPendingMainPosts = { queueCleared++ },
            )
        controller.attachNavigatorPort(navPort)
        controller.onButtonTapped()
        assertEquals(State.LISTENING, controller.state)

        // Queue a guidance callback before destroy, then destroy before it runs.
        navPort.emitGuidancePlaying(true)
        assertEquals(1, queuedMainBlocks.size)

        isDestroyed = true
        controller.destroy()

        assertEquals(1, queueCleared)
        assertTrue(recognizer.destroyed)
        assertTrue(tts.shutdownCalled)
        assertEquals(1, navPort.removedListeners)

        // Executing any already-queued block or late recognizer/TTS callback must be a no-op.
        queuedMainBlocks.forEach { it() }
        recognizer.emitError(SpeechRecognizer.ERROR_NETWORK)
        recognizer.emitResults("Late transcript")
        tts.emitFinished("nav-assistant-1")

        assertEquals(State.IDLE, controller.state)
        assertEquals(0, stateChangesAfterDestroy)
        assertEquals(0, errorsAfterDestroy)
        assertTrue(tts.spokenTexts.isEmpty())
    }

    private class FakeSpeechRecognizerPort : SpeechRecognizerPort {
        private var callbacks: SpeechRecognitionCallbacks? = null
        var stopListeningCalls = 0
        var cancelCalls = 0
        var destroyed = false

        override fun setCallbacks(callbacks: SpeechRecognitionCallbacks) {
            this.callbacks = callbacks
        }

        override fun startListening(languageTag: String) = Unit

        override fun stopListening() {
            stopListeningCalls++
        }

        override fun cancel() {
            cancelCalls++
        }

        override fun destroy() {
            destroyed = true
        }

        fun emitResults(transcript: String) {
            callbacks?.onTranscript(transcript)
        }

        fun emitError(error: Int) {
            callbacks?.onError(error)
        }
    }

    private class FakeTextToSpeechPort(
        private val speakResult: Int = TextToSpeech.SUCCESS,
    ) : TextToSpeechPort {
        private var onFinished: ((String?) -> Unit)? = null
        val spokenTexts = mutableListOf<String>()
        var lastUtteranceId: String? = null
        var stopCalls = 0
        var shutdownCalled = false

        override fun setOnUtteranceFinished(listener: (utteranceId: String?) -> Unit) {
            onFinished = listener
        }

        override fun speak(text: String, utteranceId: String): Int {
            spokenTexts.add(text)
            lastUtteranceId = utteranceId
            return speakResult
        }

        override fun stop() {
            stopCalls++
        }

        override fun shutdown() {
            shutdownCalled = true
        }

        fun emitFinished(utteranceId: String) {
            onFinished?.invoke(utteranceId)
        }
    }

    private class FakeAudioFocusPort(
        var grantExclusive: Boolean = true,
        var grantDuck: Boolean = true,
    ) : AudioFocusPort {
        private var listener: ((Int) -> Unit)? = null
        var exclusiveRequests = 0
        var exclusiveAbandons = 0
        var duckRequests = 0
        var duckAbandons = 0

        override fun setOnAudioFocusChangeListener(listener: ((Int) -> Unit)?) {
            this.listener = listener
        }

        override fun requestExclusiveFocus(): Boolean {
            exclusiveRequests++
            return grantExclusive
        }

        override fun abandonExclusiveFocus() {
            exclusiveAbandons++
        }

        override fun requestDuckFocus(): Boolean {
            duckRequests++
            return grantDuck
        }

        override fun abandonDuckFocus() {
            duckAbandons++
        }

        fun emitFocusChange(focusChange: Int) {
            listener?.invoke(focusChange)
        }
    }

    private class FakeNavigatorAudioPort : NavigatorAudioPort {
        override val identityToken: Any = Any()
        val appliedSettings = mutableListOf<AudioGuidanceSettings>()
        var removedListeners = 0
        private var playbackListener: Navigator.AudioGuidancePlaybackListener? = null

        override fun setAudioGuidanceSettings(settings: AudioGuidanceSettings) {
            appliedSettings.add(settings)
        }

        override fun addAudioGuidancePlaybackListener(listener: Navigator.AudioGuidancePlaybackListener) {
            playbackListener = listener
        }

        override fun removeAudioGuidancePlaybackListener(listener: Navigator.AudioGuidancePlaybackListener) {
            if (playbackListener === listener) {
                playbackListener = null
                removedListeners++
            }
        }

        fun emitGuidancePlaying(isPlaying: Boolean) {
            playbackListener?.onAudioGuidancePlaybackChanged(isPlaying)
        }
    }
}
