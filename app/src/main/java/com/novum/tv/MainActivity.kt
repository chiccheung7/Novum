package com.novum.tv

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.novum.tv.cast.CastReceiverOption
import com.novum.tv.cast.DlnaCastController
import com.novum.tv.cast.DlnaReceiver
import com.novum.tv.cast.LocalCastReceiver
import com.novum.tv.cast.dlnaReceivingEnabled
import com.novum.tv.core.designsystem.R as DesignR
import com.novum.tv.perf.attachJankStats
import com.novum.tv.ui.NovumApp
import com.novum.tv.ui.component.NovumFastNav
import com.novum.tv.ui.screen.login.UhdBrowserAuthorization
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Hosts Compose and scopes the optional DLNA receiver to the visible TV window. */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var browserAuthorization: UhdBrowserAuthorization
    @Inject lateinit var castController: DlnaCastController
    private var receiver: DlnaReceiver? = null
    private var enabled by mutableStateOf(true)
    private var visible = false
    private val localNetworkPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startIfVisible() else {
            enabled = false
            Toast.makeText(this, DesignR.string.cast_local_network_denied, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        receiveAuthorization(intent)
        enableEdgeToEdge()
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.statusBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        attachJankStats(window)
        enabled = savedInstanceState
            ?.takeIf { it.containsKey("dlna") }
            ?.getBoolean("dlna")
            ?: dlnaReceivingEnabled
        setContent {
            val option = CastReceiverOption(enabled) { value ->
                dlnaReceivingEnabled = value
                setReceiving(value)
            }
            CompositionLocalProvider(LocalCastReceiver provides option) {
                NovumApp()
            }
        }
        // LAN Emby and Jellyfin servers also require this permission, independent of DLNA.
        if (savedInstanceState == null && needsPermission()) localNetworkPermission.launch(LOCAL_NETWORK_PERMISSION)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("dlna", enabled)
        super.onSaveInstanceState(outState)
    }

    // androidx.core restricts its entire base class. This is Activity's public input callback,
    // and calling super retains AndroidX's existing event dispatch.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (shouldDeferImageLoading(event.action, event.keyCode)) NovumFastNav.onUserInteraction()
        return super.dispatchKeyEvent(event)
    }

    private fun needsPermission() = Build.VERSION.SDK_INT >= 37 &&
        checkSelfPermission(LOCAL_NETWORK_PERMISSION) != PackageManager.PERMISSION_GRANTED

    private fun setReceiving(value: Boolean) {
        enabled = value
        if (!value) {
            closeReceiver()
            castController.stop()
        } else if (needsPermission()) localNetworkPermission.launch(LOCAL_NETWORK_PERMISSION)
        else startIfVisible()
    }

    private fun startIfVisible() {
        if (!visible || !enabled || receiver != null || needsPermission()) return
        val next = DlnaReceiver(applicationContext, castController)
        receiver = next
        next.start { ready ->
            runOnUiThread {
                if (receiver !== next || ready) return@runOnUiThread
                setReceiving(false)
                Toast.makeText(this, DesignR.string.cast_receiver_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun closeReceiver() {
        val previous = receiver
        receiver = null
        previous?.close()
    }

    override fun onStart() {
        super.onStart()
        visible = true
        startIfVisible()
    }

    override fun onStop() {
        visible = false
        closeReceiver()
        if (!isChangingConfigurations) castController.stop()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveAuthorization(intent)
    }

    override fun onDestroy() {
        if (isFinishing) browserAuthorization.cancel()
        super.onDestroy()
    }

    private fun receiveAuthorization(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) browserAuthorization.receive(intent.dataString)
        // Do not retain a consumed code in the Activity's saved/restored Intent.
        if (intent?.data?.scheme == "uhdnow") intent.data = null
    }

    private companion object {
        const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}

/** Cover the first key and page-return actions before dispatch reaches individual focus targets. */
internal fun shouldDeferImageLoading(action: Int, keyCode: Int): Boolean =
    action == KeyEvent.ACTION_DOWN && when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK -> true
        else -> false
    }
