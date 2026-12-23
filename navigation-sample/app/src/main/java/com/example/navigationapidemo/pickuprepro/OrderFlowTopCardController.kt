package com.example.navigationapidemo.pickuprepro

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

internal class OrderFlowTopCardController(private val context: Context) {

    companion object {
        private const val CARD_CORNER_DP = 16
        private const val ROW_PADDING_DP = 14
        private const val ICON_SCOOTER = "\uD83D\uDEF5"
        private const val ICON_LOCATION = "\uD83D\uDCCD"
        private const val ICON_CHEVRON = "\u2304"
    }

    fun createCard(title: String?, subtitle: String?, onChevronClick: (() -> Unit)? = null): View? {
        if (title.isNullOrBlank()) return null
        val corner = dp(CARD_CORNER_DP).toFloat()
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            addView(
                row(
                    background = ReproColors.BASE_TEAL_700,
                    radii = floatArrayOf(corner, corner, corner, corner, corner, corner, corner, corner),
                    leading = ICON_LOCATION,
                    text = title,
                    bold = true,
                    trailing = ICON_CHEVRON,
                    onTrailingClick = onChevronClick,
                ).apply { translationZ = 1f }
            )
            if (!subtitle.isNullOrBlank()) {
                addView(
                    row(
                        background = ReproColors.BASE_TEAL_900,
                        radii = floatArrayOf(0f, 0f, 0f, 0f, corner, corner, corner, corner),
                        leading = ICON_SCOOTER,
                        text = subtitle,
                        bold = false,
                        trailing = null,
                        extraTopPaddingPx = corner.toInt(),
                    ).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply { topMargin = -corner.toInt() }
                    }
                )
            }
        }
    }

    private fun row(
        background: Int,
        radii: FloatArray,
        leading: String,
        text: String,
        bold: Boolean,
        trailing: String?,
        onTrailingClick: (() -> Unit)? = null,
        extraTopPaddingPx: Int = 0,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        this.background = GradientDrawable().apply {
            setColor(background)
            cornerRadii = radii
        }
        val pad = dp(ROW_PADDING_DP)
        setPadding(pad, pad + extraTopPaddingPx, pad, pad)
        addView(TextView(context).apply {
            this.text = leading
            textSize = 20f
            setTextColor(ReproColors.WHITE)
        })
        addView(
            TextView(context).apply {
                this.text = text
                textSize = if (bold) 16f else 14f
                setTextColor(ReproColors.WHITE)
                if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) },
        )
        trailing?.let {
            addView(TextView(context).apply {
                this.text = it
                textSize = 20f
                setTextColor(ReproColors.WHITE)
                onTrailingClick?.let { click -> setOnClickListener { click() } }
            })
        }
    }

    private fun dp(value: Int) = Math.round(value * context.resources.displayMetrics.density)
}
