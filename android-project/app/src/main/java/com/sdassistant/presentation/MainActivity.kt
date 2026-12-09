package com.sdassistant.presentation

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import com.sdassistant.SDAssistantApp
import com.sdassistant.domain.session.SessionState
import com.sdassistant.service.BackgroundAudioService
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Minimal Compose host that renders your exact approved UI without modifying its layout,
 * bridging mute, call toggle, live captions, timer, orb pulse, and tool confirmations
 * directly to AssistantViewModel and BackgroundAudioService.
 */
class MainActivity : ComponentActivity() {

    private val viewModel: AssistantViewModel by viewModels {
        AssistantViewModel.Factory((application as SDAssistantApp).container)
    }

    private var webViewRef: WebView? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.permissionManager.refresh(this)
        if (viewModel.permissionManager.hasMicrophonePermission()) {
            BackgroundAudioService.start(this)
            viewModel.toggleCallSession()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val missing = viewModel.permissionManager.requiredVoicePermissions()
        if (missing.isEmpty()) {
            BackgroundAudioService.start(this)
        }

        setContent {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        addJavascriptInterface(SdWebBridge(), "SDAndroid")
                        loadUrl("file:///android_asset/sd_assistant_ui.html")
                        webViewRef = this
                    }
                }
            )
        }

        lifecycleScope.launch {
            viewModel.uiState.collect { state ->
                pushStateToApprovedUi(state)
            }
        }
    }

    private fun pushStateToApprovedUi(state: AssistantUiState) {
        val payload = JSONObject().apply {
            put("active", state.sessionState == SessionState.ACTIVE || state.sessionState == SessionState.CONNECTING)
            put("muted", state.isMuted)
            put("elapsedSeconds", state.elapsedSeconds)
            put("caption", state.lastError ?: state.liveCaption)
            put("amplitude", state.orbAmplitude.toDouble())
            state.pendingConfirmation?.let { pending ->
                put("pendingSummary", pending.summary)
            }
        }
        val js = "window.onSdAssistantState && window.onSdAssistantState(${JSONObject.quote(payload.toString())});"
        webViewRef?.post { webViewRef?.evaluateJavascript(js, null) }
    }

    inner class SdWebBridge {
        @JavascriptInterface
        fun onToggleCall() {
            runOnUiThread {
                val missing = viewModel.permissionManager.requiredVoicePermissions()
                if (missing.isNotEmpty()) {
                    missing.forEach { viewModel.permissionManager.markRequested(it) }
                    permissionLauncher.launch(missing)
                } else {
                    BackgroundAudioService.start(this@MainActivity)
                    viewModel.toggleCallSession()
                }
            }
        }

        @JavascriptInterface
        fun onToggleMute() {
            runOnUiThread { viewModel.toggleMute() }
        }

        @JavascriptInterface
        fun onConfirmTool(approved: Boolean) {
            runOnUiThread { viewModel.confirmSensitiveTool(approved) }
        }
    }
}
