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

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import com.example.navigationapidemo.R
import com.google.android.material.floatingactionbutton.FloatingActionButton

/**
 * Neutral push-to-talk floating action button representing [VoiceAssistantController.State].
 * Uses neutral microphone/assistant vector icons so developers can swap any LLM backend.
 */
class VoiceAssistantButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    private val pulseRing: View
    private val fab: FloatingActionButton
    private var activeAnimator: AnimatorSet? = null
    private var spinAnimator: ObjectAnimator? = null
    private var onTapListener: (() -> Unit)? = null

    init {
        clipChildren = false
        clipToPadding = false
        elevation = dp(12f)

        val ringSize = dp(72f).toInt()
        val fabMargin = dp(8f).toInt()

        pulseRing =
            View(context).apply {
                layoutParams = LayoutParams(ringSize, ringSize, Gravity.CENTER)
                background =
                    GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(ContextCompat.getColor(context, R.color.assistant_listening))
                    }
                alpha = 0f
                visibility = View.INVISIBLE
            }

        fab =
            FloatingActionButton(context).apply {
                layoutParams =
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
                        .apply { setMargins(fabMargin, fabMargin, fabMargin, fabMargin) }
                compatElevation = dp(12f)
                imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, android.R.color.white))
                setOnClickListener { view ->
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onTapListener?.invoke()
                }
            }

        addView(pulseRing)
        addView(fab)
        renderState(VoiceAssistantController.State.IDLE)
    }

    fun setOnAssistantTapListener(listener: () -> Unit) {
        onTapListener = listener
    }

    fun renderState(state: VoiceAssistantController.State) {
        stopAnimators()
        when (state) {
            VoiceAssistantController.State.IDLE -> {
                val color = ContextCompat.getColor(context, R.color.assistant_idle)
                fab.backgroundTintList = ColorStateList.valueOf(color)
                fab.setImageResource(R.drawable.ic_assistant_mic)
                fab.contentDescription = context.getString(R.string.assistant_cd_idle)
                pulseRing.visibility = View.INVISIBLE
            }

            VoiceAssistantController.State.LISTENING -> {
                val color = ContextCompat.getColor(context, R.color.assistant_listening)
                fab.backgroundTintList = ColorStateList.valueOf(color)
                fab.setImageResource(R.drawable.ic_assistant_stop)
                fab.contentDescription = context.getString(R.string.assistant_cd_listening)
                startPulse(color, durationMs = 900L)
            }

            VoiceAssistantController.State.THINKING -> {
                val color = ContextCompat.getColor(context, R.color.assistant_thinking)
                fab.backgroundTintList = ColorStateList.valueOf(color)
                fab.setImageResource(R.drawable.ic_assistant_thinking)
                fab.contentDescription = context.getString(R.string.assistant_cd_thinking)
                pulseRing.visibility = View.INVISIBLE
                startSpin()
            }

            VoiceAssistantController.State.SPEAKING -> {
                val color = ContextCompat.getColor(context, R.color.assistant_speaking)
                fab.backgroundTintList = ColorStateList.valueOf(color)
                fab.setImageResource(R.drawable.ic_assistant_speaking)
                fab.contentDescription = context.getString(R.string.assistant_cd_speaking)
                startPulse(color, durationMs = 1200L)
            }
        }
    }

    fun cleanup() {
        stopAnimators()
        onTapListener = null
    }

    override fun onDetachedFromWindow() {
        stopAnimators()
        super.onDetachedFromWindow()
    }

    private fun startPulse(color: Int, durationMs: Long) {
        (pulseRing.background as? GradientDrawable)?.setColor(color)
        pulseRing.visibility = View.VISIBLE
        pulseRing.scaleX = 0.85f
        pulseRing.scaleY = 0.85f
        pulseRing.alpha = 0.45f

        val scaleX =
            ObjectAnimator.ofFloat(pulseRing, View.SCALE_X, 0.85f, 1.35f).apply {
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.RESTART
            }
        val scaleY =
            ObjectAnimator.ofFloat(pulseRing, View.SCALE_Y, 0.85f, 1.35f).apply {
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.RESTART
            }
        val alphaAnim =
            ObjectAnimator.ofFloat(pulseRing, View.ALPHA, 0.45f, 0f).apply {
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.RESTART
            }

        activeAnimator =
            AnimatorSet().apply {
                duration = durationMs
                playTogether(scaleX, scaleY, alphaAnim)
                start()
            }
    }

    private fun startSpin() {
        spinAnimator =
            ObjectAnimator.ofFloat(fab, View.ROTATION, 0f, 360f).apply {
                duration = 1100L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                start()
            }
    }

    private fun stopAnimators() {
        activeAnimator?.cancel()
        activeAnimator = null
        spinAnimator?.cancel()
        spinAnimator = null
        fab.rotation = 0f
        pulseRing.alpha = 0f
        pulseRing.scaleX = 1f
        pulseRing.scaleY = 1f
        pulseRing.visibility = View.INVISIBLE
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}

