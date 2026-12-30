package de.autoknigge.fotowerkstatt

import android.content.Context
import android.view.Gravity
import android.widget.TextView
import androidx.core.content.ContextCompat

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

/** 3D-Kachel als Knopf. */
fun Context.tileButton(text: String, bg: Int, size: Float = 17f): TextView = TextView(this).apply {
    this.text = text
    textSize = size
    gravity = Gravity.CENTER
    setTextColor(ContextCompat.getColor(context, R.color.text_hell))
    setBackgroundResource(bg)
    minHeight = dp(60)
    setPadding(dp(12), dp(8), dp(14), dp(12))
    isClickable = true
    isFocusable = true
}

fun Context.label(text: String, size: Float = 15f): TextView = TextView(this).apply {
    this.text = text
    textSize = size
    setTextColor(ContextCompat.getColor(context, R.color.text_hell))
    setPadding(dp(4), dp(6), dp(4), dp(6))
}
