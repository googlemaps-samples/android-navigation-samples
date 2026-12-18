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
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.navigationapidemo.BuildConfig
import com.example.navigationapidemo.R
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.libraries.navigation.NavigationApi
import com.google.android.libraries.navigation.NavigationApi.NavigatorListener
import com.google.android.libraries.navigation.NavigationView
import com.google.android.libraries.navigation.Navigator
import com.google.android.libraries.navigation.Navigator.RouteStatus
import com.google.android.libraries.navigation.SimulationOptions
import com.google.android.libraries.navigation.Waypoint
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Reference Navigation SDK Agentic Capabilities (Experimental) voice assistant activity using
 * Android Views.
 *
 * Holds zero LLM API keys: exchanges JSON turns with `:server` and executes NavSDK tools locally
 * through [NavSdkToolBridge].
 */
class AgenticNavActivity : AppCompatActivity() {

    private lateinit var navView: NavigationView
    private lateinit var topControlsRow: LinearLayout
    private lateinit var serverStatusView: TextView
    private lateinit var startDemoRouteButton: Button
    private lateinit var micControlView: View
    private lateinit var answerFooterView: View
    private lateinit var openTranscriptButton: TextView
    private lateinit var dismissBannerButton: TextView
    private lateinit var answerTextView: TextView
    private lateinit var metaTextView: TextView
    private lateinit var groundingDisclosureView: TextView
    private lateinit var sourcesToggleView: TextView
    private lateinit var sourcesContainer: LinearLayout
    private lateinit var transcriptPillButton: TextView
    private lateinit var assistantButton: VoiceAssistantButton
    private lateinit var stopConfirmOverlay: View
    private lateinit var stopConfirmCard: View
    private lateinit var stopConfirmCancelButton: Button
    private lateinit var stopConfirmAcceptButton: Button
    private lateinit var layoutDelegate: AgenticNavigationLayoutDelegate
    private lateinit var transcriptOverlay: View
    private lateinit var transcriptCloseButton: TextView
    private lateinit var transcriptDisclosureView: TextView
    private lateinit var transcriptEmptyView: TextView
    private lateinit var transcriptScrollView: ScrollView
    private lateinit var transcriptListContainer: LinearLayout

    private lateinit var agentClient: RemoteAgentClient
    private lateinit var voiceController: VoiceAssistantController

    private var navigator: Navigator? = null
    private var googleMap: GoogleMap? = null
    private var originMarker: Marker? = null
    private var wasGuidanceRunning: Boolean = false
    private var hasArrivedCurrentRoute: Boolean = false
    private var arrivalListener: Navigator.ArrivalListener? = null
    private var pendingStopConfirmContinuation: CancellableContinuation<Boolean>? = null
    private var stopConfirmCountdownJob: Job? = null
    private var simulatorRepinJob: Job? = null
    // In-memory-only session transcript (never persisted to disk, SharedPreferences, or Bundle).
    private val transcriptStore = AgentTranscriptStore()
    private var pendingTurnForBanner: AgentTranscriptTurn? = null
    private var compactSourcesExpanded: Boolean = false
    private var debugAskReceiver: BroadcastReceiver? = null

    private val overlayBackCallback =
        object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                if (stopConfirmOverlay.visibility == View.VISIBLE) {
                    resolveStopNavigationConfirmation(false)
                } else if (transcriptOverlay.visibility == View.VISIBLE) {
                    closeTranscriptOverlay()
                }
            }
        }

    private val recordAudioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                voiceController.onButtonTapped()
            } else {
                showToast(getString(R.string.assistant_mic_permission_required))
            }
        }

    @SuppressLint("MissingPermission")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_agentic_nav)

        enableFullScreenMode()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onBackPressedDispatcher.addCallback(this, overlayBackCallback)

        navView = findViewById(R.id.agentic_navigation_view)
        topControlsRow = findViewById(R.id.agentic_top_controls_row)
        serverStatusView = findViewById(R.id.agentic_server_status)
        startDemoRouteButton = findViewById(R.id.agentic_start_demo_route)
        transcriptOverlay = findViewById(R.id.agentic_transcript_overlay)
        transcriptCloseButton = findViewById(R.id.agentic_transcript_close_button)
        transcriptDisclosureView = findViewById(R.id.agentic_transcript_disclosure)
        transcriptEmptyView = findViewById(R.id.agentic_transcript_empty)
        transcriptScrollView = findViewById(R.id.agentic_transcript_scroll)
        transcriptListContainer = findViewById(R.id.agentic_transcript_list)

        val inflater = LayoutInflater.from(this)
        micControlView = inflater.inflate(R.layout.view_agentic_mic_control, navView, false)
        assistantButton = micControlView.findViewById(R.id.agentic_voice_button)
        transcriptPillButton = micControlView.findViewById(R.id.agentic_transcript_pill_button)

        answerFooterView = inflater.inflate(R.layout.view_agentic_answer_footer, navView, false)
        openTranscriptButton = answerFooterView.findViewById(R.id.agentic_open_transcript_button)
        dismissBannerButton = answerFooterView.findViewById(R.id.agentic_dismiss_banner_button)
        answerTextView = answerFooterView.findViewById(R.id.agentic_answer_text)
        metaTextView = answerFooterView.findViewById(R.id.agentic_meta_text)
        groundingDisclosureView =
            answerFooterView.findViewById(R.id.agentic_grounding_disclosure)
        sourcesToggleView = answerFooterView.findViewById(R.id.agentic_sources_toggle)
        sourcesContainer = answerFooterView.findViewById(R.id.agentic_sources_container)

        stopConfirmOverlay = inflater.inflate(R.layout.view_agentic_stop_confirm, navView, false)
        stopConfirmCard = stopConfirmOverlay.findViewById(R.id.agentic_stop_confirm_card)
        stopConfirmCancelButton = stopConfirmOverlay.findViewById(R.id.agentic_stop_confirm_cancel)
        stopConfirmAcceptButton = stopConfirmOverlay.findViewById(R.id.agentic_stop_confirm_accept)

        applyDisplayCutoutInsets(
            transcriptSheet = findViewById(R.id.agentic_transcript_sheet),
        )

        layoutDelegate =
            AgenticNavigationLayoutDelegate(
                micControlView = micControlView,
                answerCardView = answerFooterView,
                stopConfirmOverlay = stopConfirmOverlay,
                onActiveGuidanceExited = ::updateAssistantVisibility,
            )
        navView.setLayoutDelegate(layoutDelegate)
        navView.onCreate(savedInstanceState)

        setupAgentAndVoiceController()
        setupDemoControls()
        initializeNavigationApi()
        startGuidanceVisibilityPolling()
        refreshServerHealth()
    }

    private fun setupAgentAndVoiceController() {
        agentClient =
            RemoteAgentClient(
                serverBaseUrl = BuildConfig.AGENT_SERVER_URL,
                toolBridge = NavSdkToolBridge(),
                nextStopProvider = { RemoteAgentClient.nextStopFromNavigator(navigator) },
                confirmStopNavigation = { requestStopNavigationConfirmation() },
                onGuidanceAudioChanged = { mode, volume ->
                    runOnUiThread { voiceController.syncGuidanceAudioSettings(mode, volume) }
                },
                onNavigationStopped = {
                    runOnUiThread { resetDemoScreen() }
                },
                onPartnerAction = { action ->
                    if (action.tool == COMPLETE_TRIP_TOOL) {
                        runOnUiThread { handleTripCompletedPartnerAction() }
                    }
                },
            )

        voiceController =
            VoiceAssistantController(
                context = this,
                coroutineScope = lifecycleScope,
                queryHandler = { query ->
                    val result =
                        try {
                            agentClient.askTurn(query)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            AgentTurnResult(answer = RemoteAgentClient.GENERIC_ERROR_FALLBACK)
                        }
                    pendingTurnForBanner =
                        transcriptStore.appendTurn(
                            query = query,
                            answer = result.answer,
                            partnerActions = result.partnerActions,
                            groundingSources = result.groundingSources,
                        )
                    result.answer
                },
                onStateChanged = { newState ->
                    assistantButton.renderState(newState)
                    updateAssistantVisibility()
                },
                onAnswerReady = { answer ->
                    val turn =
                        pendingTurnForBanner?.takeIf { it.answer == answer }
                            ?: transcriptStore.appendTurn(query = "", answer = answer)
                    pendingTurnForBanner = null
                    showCompanionCard(turn)
                    if (transcriptOverlay.visibility == View.VISIBLE) {
                        renderTranscriptOverlay()
                        transcriptScrollView.post {
                            transcriptScrollView.fullScroll(View.FOCUS_DOWN)
                        }
                    }
                },
                onRequestRecordAudioPermission = {
                    showToast(getString(R.string.assistant_mic_permission_required))
                    recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                },
                onListeningError = {
                    showToast(getString(R.string.assistant_speech_error))
                },
            )

        lifecycle.addObserver(voiceController)
        assistantButton.setOnAssistantTapListener {
            updateAssistantVisibility()
            voiceController.onButtonTapped()
        }
    }

    private fun setupDemoControls() {
        startDemoRouteButton.setOnClickListener { startDemoRoute() }
        serverStatusView.setOnClickListener { refreshServerHealth() }
        dismissBannerButton.setOnClickListener { hideCompanionCard() }
        openTranscriptButton.setOnClickListener { openTranscriptOverlay() }
        transcriptPillButton.setOnClickListener { openTranscriptOverlay() }
        transcriptCloseButton.setOnClickListener { closeTranscriptOverlay() }
        stopConfirmOverlay.setOnClickListener { resolveStopNavigationConfirmation(false) }
        stopConfirmCard.setOnClickListener {
            // Keep taps on the confirmation card from dismissing via the scrim.
        }
        stopConfirmCancelButton.setOnClickListener { resolveStopNavigationConfirmation(false) }
        stopConfirmAcceptButton.setOnClickListener { resolveStopNavigationConfirmation(true) }
        sourcesToggleView.setOnClickListener {
            val sourceCount = transcriptStore.latestTurn()?.groundingSources?.size ?: 0
            if (sourceCount > 0) {
                compactSourcesExpanded = !compactSourcesExpanded
                updateCompactSourcesExpansion(sourceCount)
            }
        }
        topControlsRow.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            if (view.height > 0) {
                layoutDelegate.setNavReadyTopBarHeightPx(view.height)
            }
        }
        updateAssistantVisibility()
    }

    private fun initializeNavigationApi() {
        navView.getMapAsync { map ->
            if (!isDestroyed && !isFinishing) {
                googleMap = map
                if (navigator?.isGuidanceRunning != true) {
                    showInitialPositionOnMap(animate = false)
                }
            }
        }

        NavigationApi.getNavigator(
            this,
            object : NavigatorListener {
                override fun onNavigatorReady(nav: Navigator) {
                    if (isDestroyed || isFinishing) {
                        if (!isChangingConfigurations) {
                            clearNavigationSession(nav)
                        }
                        return
                    }
                    navigator = nav
                    nav.setTaskRemovedBehavior(Navigator.TaskRemovedBehavior.QUIT_SERVICE)
                    voiceController.attachNavigator(nav)

                    arrivalListener =
                        Navigator.ArrivalListener { arrivalEvent ->
                            if (nav.isGuidanceRunning && !hasArrivedCurrentRoute) {
                                hasArrivedCurrentRoute = true
                                val arrivalPoint =
                                    nav.currentRouteSegment?.destinationLatLng
                                        ?: arrivalEvent.waypoint?.position
                                        ?: DEMO_DESTINATION_MV
                                // Pin the simulator at the arrival point (without pausing it) so
                                // NavSDK waits at the destination instead of falling back to real
                                // GPS or showing "Searching for GPS".
                                nav.simulator?.setUserLocation(arrivalPoint)
                                showToast(getString(R.string.assistant_arrived_toast))
                            }
                        }
                    nav.addArrivalListener(arrivalListener)
                    if (!nav.isGuidanceRunning) {
                        nav.simulator?.setUserLocation(DEMO_ORIGIN_MV)
                    }
                    updateAssistantVisibility()
                }

                override fun onError(@NavigationApi.ErrorCode errorCode: Int) {
                    showToast("Error loading Navigation API: $errorCode")
                }
            },
        )
    }

    private fun clearNavigationSession(nav: Navigator) {
        clearGuidanceState()
        arrivalListener?.let { nav.removeArrivalListener(it) }
        arrivalListener = null
        nav.stopGuidance()
        nav.clearDestinations()
        nav.simulator?.pause()
        nav.simulator?.unsetUserLocation()
        nav.cleanup()
    }

    private fun startDemoRoute() {
        val nav = navigator
        if (nav == null) {
            showToast(getString(R.string.assistant_navigator_not_ready))
            return
        }

        // Teleport simulator to Mountain View and route to Googleplex (1600 Amphitheatre Pkwy)
        // using a single-stop LatLng waypoint (not Place ID, so waypointSide populates even for
        // non-US testers).
        clearGuidanceState()
        nav.stopGuidance()
        nav.clearDestinations()
        nav.simulator?.resume()
        nav.simulator?.setUserLocation(DEMO_ORIGIN_MV)
        val destination =
            Waypoint.builder()
                .setLatLng(DEMO_DESTINATION_MV.latitude, DEMO_DESTINATION_MV.longitude)
                .setTitle(DEMO_DESTINATION_TITLE)
                .build()

        val pendingRoute = nav.setDestination(destination)
        pendingRoute?.setOnResultListener { status ->
            when (status) {
                RouteStatus.OK -> {
                    originMarker?.remove()
                    originMarker = null
                    val defaultSettings = VoiceAssistantController.defaultAudioGuidanceSettings()
                    nav.setAudioGuidanceSettings(defaultSettings)
                    voiceController.syncGuidanceAudioSettings("NORMAL", "NORMAL")

                    hasArrivedCurrentRoute = false
                    nav.simulator?.simulateLocationsAlongExistingRoute(
                        SimulationOptions().speedMultiplier(5f)
                    )
                    nav.startGuidance()
                    wasGuidanceRunning = true
                    resetSessionTranscript()
                    voiceController.registerAudioGuidanceListenerIfNeeded()
                    updateAssistantVisibility()
                }

                else -> showToast("Unable to start demo route: $status")
            }
        }
    }

    private fun startGuidanceVisibilityPolling() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    voiceController.registerAudioGuidanceListenerIfNeeded()
                    updateAssistantVisibility()
                    delay(GUIDANCE_POLL_INTERVAL_MILLIS)
                }
            }
        }
    }

    private fun updateAssistantVisibility() {
        if (
            !::voiceController.isInitialized ||
                isDestroyed ||
                isFinishing ||
                isChangingConfigurations
        ) {
            return
        }
        val guidanceRunning = navigator?.isGuidanceRunning == true
        topControlsRow.visibility = if (guidanceRunning) View.GONE else View.VISIBLE

        val showButton =
            guidanceRunning || voiceController.state != VoiceAssistantController.State.IDLE
        assistantButton.visibility = if (showButton) View.VISIBLE else View.GONE
        syncMicControlVisibility()

        if (wasGuidanceRunning && !guidanceRunning) {
            resetToInitialPosition()
        } else if (guidanceRunning) {
            wasGuidanceRunning = true
        }
    }

    private fun syncMicControlVisibility() {
        val shouldShow =
            assistantButton.visibility == View.VISIBLE ||
                transcriptPillButton.visibility == View.VISIBLE
        micControlView.visibility = if (shouldShow) View.VISIBLE else View.GONE
    }

    private fun showAnswerCard() {
        answerFooterView.visibility = View.VISIBLE
    }

    private fun hideCompanionCard() {
        answerFooterView.visibility = View.GONE
        updateTranscriptEntryPoints()
    }

    private fun handleTripCompletedPartnerAction() {
        val nav = navigator
        val remainingMeters = nav?.currentTimeAndDistance?.meters
        if (
            shouldResetDemoOnTripCompleted(
                hasArrived = hasArrivedCurrentRoute,
                isGuidanceRunning = nav?.isGuidanceRunning == true,
                remainingMeters = remainingMeters,
            )
        ) {
            resetDemoScreen(stopGuidance = true)
        }
    }

    private fun clearGuidanceState() {
        simulatorRepinJob?.cancel()
        simulatorRepinJob = null
        wasGuidanceRunning = false
        hasArrivedCurrentRoute = false
    }

    private fun resetDemoScreen(stopGuidance: Boolean = false) {
        if (isDestroyed || isFinishing) return
        if (wasGuidanceRunning || stopGuidance) {
            // Clear state before stopGuidance() so onActiveGuidanceExited does not reset twice.
            clearGuidanceState()
            if (stopGuidance) {
                navigator?.let { nav ->
                    nav.stopGuidance()
                    nav.clearDestinations()
                }
            }
            resetToInitialPosition()
        }
        updateAssistantVisibility()
    }

    private fun resetToInitialPosition() {
        clearGuidanceState()
        // unsetUserLocation() ends the active route simulation; setUserLocation() alone is ignored
        // while route playback runs. Delay the re-pin because NavSDK clears its stopped runner
        // asynchronously, so an immediate setUserLocation() can be dropped.
        navigator?.simulator?.let { simulator ->
            simulator.unsetUserLocation()
            simulatorRepinJob =
                lifecycleScope.launch {
                    delay(SIMULATOR_REPIN_DELAY_MILLIS)
                    if (!isFinishing && navigator?.isGuidanceRunning != true) {
                        navigator?.simulator?.setUserLocation(DEMO_ORIGIN_MV)
                    }
                }
        }
        showInitialPositionOnMap(animate = true)
    }

    private fun showInitialPositionOnMap(animate: Boolean) {
        val map = googleMap ?: return
        originMarker?.remove()
        originMarker =
            map.addMarker(
                MarkerOptions()
                    .position(DEMO_ORIGIN_MV)
                    .title(getString(R.string.assistant_demo_origin_marker))
            )
        val cameraUpdate = CameraUpdateFactory.newLatLngZoom(DEMO_ORIGIN_MV, INITIAL_CAMERA_ZOOM)
        if (animate) {
            map.animateCamera(cameraUpdate)
        } else {
            map.moveCamera(cameraUpdate)
        }
    }

    private fun refreshServerHealth() {
        serverStatusView.text = getString(R.string.assistant_server_checking)
        lifecycleScope.launch {
            val health = agentClient.checkHealth()
            if (health == null) {
                serverStatusView.text = getString(R.string.assistant_server_offline_hint)
                serverStatusView.setBackgroundColor(
                    ContextCompat.getColor(this@AgenticNavActivity, R.color.assistant_status_offline)
                )
            } else if (!health.apiKeyConfigured) {
                serverStatusView.text = getString(R.string.assistant_server_missing_key)
                serverStatusView.setBackgroundColor(
                    ContextCompat.getColor(this@AgenticNavActivity, R.color.assistant_status_warn)
                )
            } else {
                serverStatusView.text =
                    getString(R.string.assistant_server_online_fmt, health.model)
                serverStatusView.setBackgroundColor(
                    ContextCompat.getColor(this@AgenticNavActivity, R.color.assistant_status_online)
                )
            }
        }
    }

    private fun showCompanionCard(turn: AgentTranscriptTurn) {
        compactSourcesExpanded = false
        answerTextView.text = turn.answer

        if (turn.partnerActions.isNotEmpty()) {
            val summaries = turn.partnerActions.joinToString(" • ") { it.summary }
            metaTextView.text = getString(R.string.assistant_partner_actions_fmt, summaries)
            metaTextView.visibility = View.VISIBLE
        } else {
            metaTextView.visibility = View.GONE
        }

        if (turn.isMapsGrounded) {
            groundingDisclosureView.visibility = View.VISIBLE
            sourcesToggleView.visibility = View.VISIBLE
            bindGroundingSources(sourcesContainer, turn.groundingSources)
            updateCompactSourcesExpansion(turn.groundingSources.size)
        } else {
            groundingDisclosureView.visibility = View.GONE
            sourcesToggleView.visibility = View.GONE
            sourcesContainer.removeAllViews()
            sourcesContainer.visibility = View.GONE
        }

        showAnswerCard()
        updateTranscriptEntryPoints()
    }

    private fun updateCompactSourcesExpansion(sourceCount: Int) {
        val labelRes =
            if (compactSourcesExpanded) {
                R.string.assistant_sources_expanded_fmt
            } else {
                R.string.assistant_sources_collapsed_fmt
            }
        sourcesToggleView.text = getString(labelRes, sourceCount)
        sourcesContainer.visibility = if (compactSourcesExpanded) View.VISIBLE else View.GONE
    }

    private fun updateTranscriptEntryPoints() {
        val count = transcriptStore.turnCount()
        if (count <= 0) {
            openTranscriptButton.visibility = View.GONE
            transcriptPillButton.visibility = View.GONE
            syncMicControlVisibility()
            return
        }
        val label = getString(R.string.assistant_transcript_button_fmt, count)
        openTranscriptButton.text = label
        openTranscriptButton.visibility = View.VISIBLE
        transcriptPillButton.text = label
        val showPill =
            answerFooterView.visibility != View.VISIBLE &&
                transcriptOverlay.visibility != View.VISIBLE
        transcriptPillButton.visibility = if (showPill) View.VISIBLE else View.GONE
        syncMicControlVisibility()
    }

    private fun openTranscriptOverlay() {
        renderTranscriptOverlay()
        transcriptOverlay.visibility = View.VISIBLE
        updateOverlayBackCallback()
        updateTranscriptEntryPoints()
        transcriptScrollView.post { transcriptScrollView.fullScroll(View.FOCUS_DOWN) }
    }

    private fun closeTranscriptOverlay() {
        transcriptOverlay.visibility = View.GONE
        updateOverlayBackCallback()
        updateTranscriptEntryPoints()
    }

    private fun updateOverlayBackCallback() {
        overlayBackCallback.isEnabled =
            stopConfirmOverlay.visibility == View.VISIBLE ||
                transcriptOverlay.visibility == View.VISIBLE
    }

    private suspend fun requestStopNavigationConfirmation(): Boolean =
        withContext(Dispatchers.Main.immediate) {
            if (isDestroyed || isFinishing) {
                return@withContext false
            }
            resolveStopNavigationConfirmation(false)
            closeTranscriptOverlay()
            suspendCancellableCoroutine { continuation ->
                pendingStopConfirmContinuation = continuation
                stopConfirmCancelButton.text =
                    getString(
                        R.string.assistant_stop_nav_confirm_cancel_fmt,
                        STOP_CONFIRM_TIMEOUT_SECONDS,
                    )
                stopConfirmOverlay.visibility = View.VISIBLE
                layoutDelegate.bringStopConfirmOverlayToFront()
                updateOverlayBackCallback()

                stopConfirmCountdownJob =
                    lifecycleScope.launch {
                        for (remaining in STOP_CONFIRM_TIMEOUT_SECONDS downTo 1) {
                            stopConfirmCancelButton.text =
                                getString(
                                    R.string.assistant_stop_nav_confirm_cancel_fmt,
                                    remaining,
                                )
                            delay(1_000L)
                        }
                        resolveStopNavigationConfirmation(false)
                    }

                continuation.invokeOnCancellation {
                    runOnUiThread {
                        if (pendingStopConfirmContinuation === continuation) {
                            clearStopConfirmUi()
                            pendingStopConfirmContinuation = null
                        }
                    }
                }
            }
        }

    private fun resolveStopNavigationConfirmation(confirmed: Boolean) {
        clearStopConfirmUi()
        val continuation = pendingStopConfirmContinuation
        pendingStopConfirmContinuation = null
        if (continuation?.isActive == true) {
            continuation.resume(confirmed)
        }
    }

    private fun clearStopConfirmUi() {
        stopConfirmCountdownJob?.cancel()
        stopConfirmCountdownJob = null
        stopConfirmOverlay.visibility = View.GONE
        updateOverlayBackCallback()
    }

    private fun renderTranscriptOverlay() {
        val turns = transcriptStore.turns()
        transcriptDisclosureView.visibility =
            if (transcriptStore.hasGroundedTurns()) View.VISIBLE else View.GONE
        transcriptEmptyView.visibility = if (turns.isEmpty()) View.VISIBLE else View.GONE
        transcriptListContainer.removeAllViews()

        val inflater = LayoutInflater.from(this)
        for (turn in turns) {
            val turnView =
                inflater.inflate(R.layout.item_transcript_turn, transcriptListContainer, false)
            val queryView = turnView.findViewById<TextView>(R.id.transcript_turn_query)
            val replyView = turnView.findViewById<TextView>(R.id.transcript_turn_answer)
            val actionsView = turnView.findViewById<TextView>(R.id.transcript_turn_actions)
            val disclosureView = turnView.findViewById<TextView>(R.id.transcript_turn_disclosure)
            val toggleView = turnView.findViewById<TextView>(R.id.transcript_turn_sources_toggle)
            val turnSourcesContainer =
                turnView.findViewById<LinearLayout>(R.id.transcript_turn_sources_container)

            if (turn.query.isNotBlank()) {
                queryView.text = getString(R.string.assistant_transcript_you_fmt, turn.query)
                queryView.visibility = View.VISIBLE
            } else {
                queryView.visibility = View.GONE
            }
            replyView.text = turn.answer

            if (turn.partnerActions.isNotEmpty()) {
                val summaries = turn.partnerActions.joinToString(" • ") { it.summary }
                actionsView.text = getString(R.string.assistant_partner_actions_fmt, summaries)
                actionsView.visibility = View.VISIBLE
            } else {
                actionsView.visibility = View.GONE
            }

            if (turn.isMapsGrounded) {
                disclosureView.visibility = View.VISIBLE
                toggleView.visibility = View.VISIBLE
                bindGroundingSources(turnSourcesContainer, turn.groundingSources)

                var expanded = true
                fun updateTurnSourcesToggle() {
                    val labelRes =
                        if (expanded) {
                            R.string.assistant_sources_expanded_fmt
                        } else {
                            R.string.assistant_sources_collapsed_fmt
                        }
                    toggleView.text = getString(labelRes, turn.groundingSources.size)
                    turnSourcesContainer.visibility = if (expanded) View.VISIBLE else View.GONE
                }
                updateTurnSourcesToggle()
                toggleView.setOnClickListener {
                    expanded = !expanded
                    updateTurnSourcesToggle()
                }
            } else {
                disclosureView.visibility = View.GONE
                toggleView.visibility = View.GONE
                turnSourcesContainer.visibility = View.GONE
            }

            transcriptListContainer.addView(turnView)
        }
    }

    private fun bindGroundingSources(
        container: LinearLayout,
        sources: List<GroundingSourcePayload>,
    ) {
        container.removeAllViews()
        val inflater = LayoutInflater.from(this)
        val googleMapsText = getString(R.string.assistant_google_maps_attribution)
        val attributionColor =
            ContextCompat.getColor(this, R.color.assistant_google_maps_attribution)
        val attributionTypeface =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                Typeface.create(Typeface.SANS_SERIF, 400, false)
            } else {
                Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }

        for (source in sources) {
            val row = inflater.inflate(R.layout.item_grounding_source, container, false)
            val titleView = row.findViewById<TextView>(R.id.grounding_source_title)
            val attributionView = row.findViewById<TextView>(R.id.grounding_source_attribution)

            titleView.text = source.title
            titleView.paintFlags = titleView.paintFlags or Paint.UNDERLINE_TEXT_FLAG

            attributionView.text = googleMapsText
            attributionView.setTextColor(attributionColor)
            attributionView.typeface = attributionTypeface
            attributionView.setSingleLine(true)
            attributionView.maxLines = 1

            row.contentDescription =
                getString(R.string.assistant_source_row_cd_fmt, source.title)
            row.setOnClickListener { openGroundingSource(source) }
            container.addView(row)
        }
    }

    private fun openGroundingSource(source: GroundingSourcePayload) {
        val uriString = source.uri.trim()
        if (!AgentTranscriptStore.isAllowedSourceUri(uriString)) {
            showToast(getString(R.string.assistant_open_source_error))
            return
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uriString))
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            showToast(getString(R.string.assistant_open_source_error))
        }
    }

    private fun resetSessionTranscript() {
        transcriptStore.clear()
        pendingTurnForBanner = null
        compactSourcesExpanded = false
        sourcesContainer.removeAllViews()
        sourcesContainer.visibility = View.GONE
        groundingDisclosureView.visibility = View.GONE
        sourcesToggleView.visibility = View.GONE
        hideCompanionCard()
        transcriptListContainer.removeAllViews()
        closeTranscriptOverlay()
    }

    private fun registerDebugAskReceiver() {
        if (!BuildConfig.DEBUG) return
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val query = intent?.getStringExtra(EXTRA_QUERY)?.trim()
                    if (!query.isNullOrEmpty()) {
                        voiceController.ask(query)
                    }
                }
            }
        val filter = IntentFilter(ACTION_ASK_AGENT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(
                receiver,
                filter,
                Manifest.permission.DUMP,
                null,
                Context.RECEIVER_EXPORTED,
            )
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, filter, Manifest.permission.DUMP, null)
        }
        debugAskReceiver = receiver
    }

    private fun unregisterDebugAskReceiver() {
        debugAskReceiver?.let { receiver ->
            try {
                unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
                // Already unregistered.
            }
        }
        debugAskReceiver = null
    }

    private fun enableFullScreenMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes =
                window.attributes.apply {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
        }
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun applyDisplayCutoutInsets(
        transcriptSheet: View,
    ) {
        val topLeft = topControlsRow.paddingLeft
        val topTop = topControlsRow.paddingTop
        val topRight = topControlsRow.paddingRight
        val topBottom = topControlsRow.paddingBottom

        val sheetLeft = transcriptSheet.paddingLeft
        val sheetTop = transcriptSheet.paddingTop
        val sheetRight = transcriptSheet.paddingRight
        val sheetBottom = transcriptSheet.paddingBottom

        val rootContainer = findViewById<View>(R.id.agentic_root_container)
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { _, windowInsets ->
            val cutout = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
            topControlsRow.setPadding(
                topLeft + cutout.left,
                topTop + cutout.top,
                topRight + cutout.right,
                topBottom,
            )
            transcriptSheet.setPadding(
                sheetLeft + cutout.left,
                sheetTop + cutout.top,
                sheetRight + cutout.right,
                sheetBottom + cutout.bottom,
            )
            windowInsets
        }
        ViewCompat.requestApplyInsets(rootContainer)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enableFullScreenMode()
        }
    }

    override fun onStart() {
        super.onStart()
        navView.onStart()
        registerDebugAskReceiver()
    }

    override fun onResume() {
        super.onResume()
        navView.onResume()
    }

    override fun onPause() {
        navView.onPause()
        super.onPause()
    }

    override fun onStop() {
        unregisterDebugAskReceiver()
        navView.onStop()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        navView.onSaveInstanceState(outState)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        navView.onTrimMemory(level)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        navView.onConfigurationChanged(newConfig)
    }

    override fun onDestroy() {
        resolveStopNavigationConfirmation(false)
        unregisterDebugAskReceiver()
        lifecycle.removeObserver(voiceController)
        voiceController.destroy()
        assistantButton.cleanup()
        resetSessionTranscript()
        assistantButton.visibility = View.GONE
        transcriptPillButton.visibility = View.GONE
        micControlView.visibility = View.GONE
        answerFooterView.visibility = View.GONE

        originMarker?.remove()
        originMarker = null
        googleMap?.clear()
        googleMap = null

        navigator?.let { nav ->
            arrivalListener?.let { nav.removeArrivalListener(it) }
            arrivalListener = null
            if (!isChangingConfigurations) {
                clearNavigationSession(nav)
            }
        }
        navigator = null

        navView.onDestroy()
        super.onDestroy()
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        const val ACTION_ASK_AGENT = "com.example.navigationapidemo.ACTION_ASK_AGENT"
        const val EXTRA_QUERY = "query"

        private const val COMPLETE_TRIP_TOOL = "completeTrip"
        internal const val COMPLETE_TRIP_RESET_DISTANCE_METERS = 100
        private const val GUIDANCE_POLL_INTERVAL_MILLIS = 5_000L
        private const val SIMULATOR_REPIN_DELAY_MILLIS = 250L

        internal fun shouldResetDemoOnTripCompleted(
            hasArrived: Boolean,
            isGuidanceRunning: Boolean,
            remainingMeters: Int?,
        ): Boolean {
            if (hasArrived) return true
            if (!isGuidanceRunning) return false
            return remainingMeters != null && remainingMeters <= COMPLETE_TRIP_RESET_DISTANCE_METERS
        }
        private const val STOP_CONFIRM_TIMEOUT_SECONDS = 8
        private const val INITIAL_CAMERA_ZOOM = 15f
        // Mountain View demo route -> Googleplex (1600 Amphitheatre Pkwy, Mountain View).
        private val DEMO_ORIGIN_MV = LatLng(37.397414, -122.023882)
        private val DEMO_DESTINATION_MV = LatLng(37.422000, -122.084058)
        private const val DEMO_DESTINATION_TITLE = "Googleplex"
    }
}
