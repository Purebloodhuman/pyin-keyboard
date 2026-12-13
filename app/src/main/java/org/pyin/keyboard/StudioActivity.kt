package org.pyin.keyboard

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class StudioActivity : Activity() {
    private lateinit var setupStatus: TextView
    private lateinit var mic: Button
    private lateinit var translation: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
            isFocusableInTouchMode = true
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
            setOnApplyWindowInsetsListener { view, insets ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    val ime = insets.getInsets(WindowInsets.Type.ime())
                    view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
                } else {
                    view.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
                }
                insets
            }
        }
        setContentView(scroll)
        content.addView(TextView(this).apply { text = "Pyin Keyboard"; textSize = 30f })
        content.addView(TextView(this).apply {
            text = "မြန်မာ · English"
            textSize = 20f
            setPadding(0, dp(6), 0, dp(20))
        })
        setupStatus = TextView(this).apply { textSize = 16f }
        content.addView(setupStatus)
        content.action("Enable keyboard") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        content.action("Choose keyboard") { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
        mic = content.action("Allow microphone for dictation") {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        }
        translation = content.action("Download Burmese-to-English model · 424 MB") {
            downloadTranslation()
        }
        content.addView(EditText(this).apply {
            hint = "Try typing here"
            textSize = 20f
            minLines = 3
            maxLines = 5
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setSaveEnabled(false)
        })
        content.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::mic.isInitialized) updateStatus()
    }

    private fun updateStatus() {
        val enabled = getSystemService(InputMethodManager::class.java).enabledInputMethodList.any {
            it.packageName == packageName
        }
        val selected = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.substringBefore('/') == packageName
        setupStatus.text = when {
            selected -> "Pyin is your active keyboard."
            enabled -> "Choose Pyin as your active keyboard."
            else -> "Enable Pyin in Android Settings to begin."
        }
        val allowed = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        mic.text = if (allowed) "Microphone enabled" else "Allow microphone for dictation"
        mic.isEnabled = !allowed
        if (OfflineTranslation(this).ready) {
            translation.text = "Offline English translation ready"
            translation.isEnabled = false
        }
    }

    private fun downloadTranslation() {
        val model = OfflineTranslation(applicationContext)
        translation.isEnabled = false
        translation.text = "Downloading translation model…"
        Thread({
            val success = runCatching { model.download() }.isSuccess
            runOnUiThread {
                if (!isDestroyed) {
                    translation.text = if (success) "Offline English translation ready"
                        else "Download failed. Tap to retry."
                    translation.isEnabled = !success
                }
            }
        }, "pyin-model-download").start()
    }

    private fun LinearLayout.action(title: String, press: () -> Unit): Button =
        Button(this@StudioActivity).apply {
            text = title
            isAllCaps = false
            minHeight = dp(48)
            setOnClickListener { press() }
            addView(this)
        }
}

internal fun Context.dp(value: Int): Int = (resources.displayMetrics.density * value + 0.5f).toInt()
