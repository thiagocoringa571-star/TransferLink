package com.transferlink.app

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private var waitingForAccessibility = false

    private val captureConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val service = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, service)
            status.text = "Permissions granted. Screen capture is active on this device. Connection to the other phone is not available yet."
        } else {
            status.text = "Screen sharing was not approved. Tap AUTHORIZE ACCESS to try again."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        home()
    }

    override fun onResume() {
        super.onResume()
        if (waitingForAccessibility) {
            waitingForAccessibility = false
            if (isAccessibilityEnabled()) {
                requestScreenSharing()
            } else {
                status.text = "Accessibility permission was not enabled. Tap AUTHORIZE ACCESS to continue."
            }
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val expected = ComponentName(this, RemoteAccessibilityService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        return splitter.any { it.equals(expected, ignoreCase = true) }
    }

    private fun beginAuthorization() {
        if (!isAccessibilityEnabled()) {
            waitingForAccessibility = true
            status.text = "Enable Promoções da Shoppe in Android Accessibility settings, then return to this app."
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } else {
            requestScreenSharing()
        }
    }

    private fun requestScreenSharing() {
        status.text = "Confirm screen sharing in the Android system dialog."
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureConsent.launch(manager.createScreenCaptureIntent())
    }

    private fun home() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
            setBackgroundColor(0xFFFFF4E8.toInt())
        }
        root.addView(TextView(this).apply {
            text = "Promoções da Shoppe"
            textSize = 28f
            setTextColor(0xFFE85D16.toInt())
            setPadding(0, 0, 0, 28)
        })
        root.addView(TextView(this).apply {
            text = "Authorize this device to continue."
            textSize = 18f
            setTextColor(0xFF713B20.toInt())
            setPadding(0, 0, 0, 28)
        })
        root.addView(Button(this).apply {
            text = "AUTHORIZE ACCESS"
            setOnClickListener { beginAuthorization() }
        })
        status = TextView(this).apply {
            text = "Tap AUTHORIZE ACCESS and follow the Android permission screens."
            textSize = 14f
            setTextColor(0xFF713B20.toInt())
            setPadding(0, 24, 0, 0)
        }
        root.addView(status)
        root.addView(TextView(this).apply {
            text = "Android will ask you to approve Accessibility and screen sharing separately. Screen capture stays on this device for now; internet streaming and the other-phone dashboard are not connected yet."
            textSize = 13f
            setTextColor(0xFF713B20.toInt())
            setPadding(0, 20, 0, 0)
        })
        setContentView(root)
    }
}
