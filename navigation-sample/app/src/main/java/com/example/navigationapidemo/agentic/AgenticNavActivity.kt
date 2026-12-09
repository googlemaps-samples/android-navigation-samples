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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Reference Agentic Navigation SDK (v8.2.0) voice copilot activity using Android Views.
 *
 * Holds zero LLM API keys: exchanges JSON turns with `:server` and executes NavSDK tools locally
 * through [NavSdkToolBridge].
 */
class AgenticNavActivity : AppCompatActivity() {

    private lateinit var navView: NavigationView
    private lateinit var topControlsRow: LinearLayout
    private lateinit var serverStatusView: TextView
    private lateinit var startDemoRouteButton: Button
    private lateinit var answerBanner: LinearLayout
    private lateinit var openTranscriptButton: TextView
    private lateinit var dismissBannerButton: TextView
    private lateinit var answerTextView: TextView
    private lateinit var metaTextView: TextView
    private lateinit var groundingDisclosureView: TextView
    private lateinit var sourcesToggleView: TextView
    private lateinit var sourcesContainer: LinearLayout
    private lateinit var transcriptPillButton: TextView
    private lateinit var assistantButton: VoiceAssistantButton
    private lateinit var transcriptOverlay: View
    private lateinit var transcriptScrim: View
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
    private var arrivalListener: Navigator.ArrivalListener? = null
    // In-memory-only session transcript (never persisted to disk, SharedPreferences, or Bundle).
    private val transcriptStore = AgentTranscriptStore()
    private var pendingTurnForBanner: AgentTranscriptTurn? = null
    private var compactSourcesExpanded: Boolean = false
    private var debugAskReceiver: BroadcastReceiver? = null

    private val transcriptBackCallback =
        object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                closeTranscriptOverlay()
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
        onBackPressedDispatcher.addCallback(this, transcriptBackCallback)

        navView = findViewById(R.id.agentic_navigation_view)
        topControlsRow = findViewById(R.id.agentic_top_controls_row)
        serverStatusView = findViewById(R.id.agentic_server_status)
        startDemoRouteButton = findViewById(R.id.agentic_start_demo_route)
        answerBanner = findViewById(R.id.agentic_answer_banner)
        openTranscriptButton = findViewById(R.id.agentic_open_transcript_button)
        dismissBannerButton = findViewById(R.id.agentic_dismiss_banner_button)
        answerTextView = findViewById(R.id.agentic_answer_text)
        metaTextView = findViewById(R.id.agentic_meta_text)
        groundingDisclosureView = findViewById(R.id.agentic_grounding_disclosure)
        sourcesToggleView = findViewById(R.id.agentic_sources_toggle)
        sourcesContainer = findViewById(R.id.agentic_sources_container)
        transcriptPillButton = findViewById(R.id.agentic_transcript_pill_button)
        assistantButton = findViewById(R.id.agentic_voice_button)
        transcriptOverlay = findViewById(R.id.agentic_transcript_overlay)
        transcriptScrim = findViewById(R.id.agentic_transcript_scrim)
        transcriptCloseButton = findViewById(R.id.agentic_transcript_close_button)
        transcriptDisclosureView = findViewById(R.id.agentic_transcript_disclosure)
        transcriptEmptyView = findViewById(R.id.agentic_transcript_empty)
        transcriptScrollView = findViewById(R.id.agentic_transcript_scroll)
        transcriptListContainer = findViewById(R.id.agentic_transcript_list)
        applyDisplayCutoutInsets(
            bottomControlsContainer = findViewById(R.id.agentic_bottom_controls_container),
            transcriptSheet = findViewById(R.id.agentic_transcript_sheet),
        )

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
                serverSecret = BuildConfig.AGENT_SERVER_SECRET,
                toolBridge = NavSdkToolBridge(),
                nextStopProvider = { RemoteAgentClient.nextStopFromNavigator(navigator) },
                onGuidanceAudioChanged = { mode, volume ->
                    runOnUiThread { voiceController.syncGuidanceAudioSettings(mode, volume) }
                },
                onNavigationStopped = {
                    runOnUiThread { updateAssistantVisibility() }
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
        dismissBannerButton.setOnClickListener {
            answerBanner.visibility = View.GONE
            updateTranscriptEntryPoints()
        }
        openTranscriptButton.setOnClickListener { openTranscriptOverlay() }
        transcriptPillButton.setOnClickListener { openTranscriptOverlay() }
        transcriptScrim.setOnClickListener { closeTranscriptOverlay() }
        transcriptCloseButton.setOnClickListener { closeTranscriptOverlay() }
        sourcesToggleView.setOnClickListener {
            val sourceCount = transcriptStore.latestTurn()?.groundingSources?.size ?: 0
            if (sourceCount > 0) {
                compactSourcesExpanded = !compactSourcesExpanded
                updateCompactSourcesExpansion(sourceCount)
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
                        clearNavigationSession(nav)
                        return
                    }
                    navigator = nav
                    nav.setTaskRemovedBehavior(Navigator.TaskRemovedBehavior.QUIT_SERVICE)
                    voiceController.attachNavigator(nav)

                    arrivalListener =
                        Navigator.ArrivalListener {
                            showToast(getString(R.string.assistant_arrived_toast))
                        }
                    nav.addArrivalListener(arrivalListener)
                    updateAssistantVisibility()
                }

                override fun onError(@NavigationApi.ErrorCode errorCode: Int) {
                    showToast("Error loading Navigation API: $errorCode")
                }
            },
        )
    }

    private fun clearNavigationSession(nav: Navigator) {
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
        val guidanceRunning = navigator?.isGuidanceRunning == true
        topControlsRow.visibility = if (guidanceRunning) View.GONE else View.VISIBLE

        val showButton =
            guidanceRunning || voiceController.state != VoiceAssistantController.State.IDLE
        assistantButton.visibility = if (showButton) View.VISIBLE else View.GONE

        if (wasGuidanceRunning && !guidanceRunning) {
            wasGuidanceRunning = false
            resetToInitialPosition()
        } else if (guidanceRunning) {
            wasGuidanceRunning = true
        }
    }

    private fun resetToInitialPosition() {
        navigator?.simulator?.pause()
        navigator?.simulator?.setUserLocation(DEMO_ORIGIN_MV)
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

        answerBanner.visibility = View.VISIBLE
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
            return
        }
        val label = getString(R.string.assistant_transcript_button_fmt, count)
        openTranscriptButton.text = label
        openTranscriptButton.visibility = View.VISIBLE
        transcriptPillButton.text = label
        val showPill =
            answerBanner.visibility != View.VISIBLE && transcriptOverlay.visibility != View.VISIBLE
        transcriptPillButton.visibility = if (showPill) View.VISIBLE else View.GONE
    }

    private fun openTranscriptOverlay() {
        renderTranscriptOverlay()
        transcriptOverlay.visibility = View.VISIBLE
        transcriptBackCallback.isEnabled = true
        updateTranscriptEntryPoints()
        transcriptScrollView.post { transcriptScrollView.fullScroll(View.FOCUS_DOWN) }
    }

    private fun closeTranscriptOverlay() {
        transcriptOverlay.visibility = View.GONE
        transcriptBackCallback.isEnabled = false
        updateTranscriptEntryPoints()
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
        answerBanner.visibility = View.GONE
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
        bottomControlsContainer: View,
        transcriptSheet: View,
    ) {
        val topLeft = topControlsRow.paddingLeft
        val topTop = topControlsRow.paddingTop
        val topRight = topControlsRow.paddingRight
        val topBottom = topControlsRow.paddingBottom

        val bottomLeft = bottomControlsContainer.paddingLeft
        val bottomTop = bottomControlsContainer.paddingTop
        val bottomRight = bottomControlsContainer.paddingRight
        val bottomBottom = bottomControlsContainer.paddingBottom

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
            bottomControlsContainer.setPadding(
                bottomLeft + cutout.left,
                bottomTop,
                bottomRight + cutout.right,
                bottomBottom + cutout.bottom,
            )
            transcriptSheet.setPadding(
                sheetLeft + cutout.left,
                sheetTop,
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
        unregisterDebugAskReceiver()
        lifecycle.removeObserver(voiceController)
        voiceController.destroy()
        assistantButton.cleanup()
        resetSessionTranscript()

        originMarker?.remove()
        originMarker = null
        googleMap?.clear()
        googleMap = null

        navigator?.let { clearNavigationSession(it) }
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

        private const val GUIDANCE_POLL_INTERVAL_MILLIS = 5_000L
        private const val INITIAL_CAMERA_ZOOM = 15f
        // Mountain View demo route -> Googleplex (1600 Amphitheatre Pkwy, Mountain View).
        private val DEMO_ORIGIN_MV = LatLng(37.397414, -122.023882)
        private val DEMO_DESTINATION_MV = LatLng(37.422000, -122.084058)
        private const val DEMO_DESTINATION_TITLE = "Googleplex"
    }
}
