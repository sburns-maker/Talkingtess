package com.talkingtess.avatar

import android.Manifest
import android.content.pm.PackageManager
import android.content.pm.ActivityInfo
import android.view.WindowManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.content.ContextCompat
import com.talkingtess.avatar.ui.VideoCallScreen
import com.talkingtess.avatar.ui.RobotFaceScreen

class MainActivity : ComponentActivity() {
    private val viewModel: TessViewModel by viewModels()

    private var pendingRobotArm = false
    private var pendingRobotTalk = false

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            when {
                pendingRobotArm -> viewModel.toggleRobotArm()
                pendingRobotTalk -> viewModel.robotTalk()
                else -> viewModel.toggleListening()
            }
        }
        pendingRobotArm = false
        pendingRobotTalk = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF8BC4C9),
                    background = Color(0xFF0F141B),
                    surface = Color(0xFF161E29),
                )
            ) {
                val prefs = remember { getSharedPreferences("tess_display", MODE_PRIVATE) }
                var robotMode by remember { mutableStateOf(true) }
                val switchMode: (Boolean) -> Unit = { enabled ->
                    viewModel.stopAllAudio()
                    prefs.edit().putBoolean("robot_mode", enabled).apply()
                    robotMode = enabled
                }
                DisposableEffect(robotMode) {
                    viewModel.setRobotMode(robotMode)
                    onDispose { viewModel.setRobotMode(false) }
                }
                val talk: () -> Unit = {
                    val hasMic = ContextCompat.checkSelfPermission(
                        this, Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (hasMic) {
                        if (robotMode) viewModel.robotTalk() else viewModel.toggleListening()
                    } else {
                        pendingRobotTalk = robotMode
                        pendingRobotArm = false
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }
                SideEffect {
                    val desired = if (robotMode) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    if (requestedOrientation != desired) requestedOrientation = desired
                    val bars = WindowCompat.getInsetsController(window, window.decorView)
                    if (robotMode) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        bars.hide(WindowInsetsCompat.Type.systemBars())
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        bars.show(WindowInsetsCompat.Type.systemBars())
                    }
                }
                BackHandler(enabled = robotMode) { switchMode(false) }
                if (robotMode) {
                    RobotFaceScreen(
                        viewModel = viewModel,
                        onTalk = talk,
                        onArm = {
                            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                viewModel.toggleRobotArm()
                            } else {
                                pendingRobotArm = true
                                pendingRobotTalk = false
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        onExit = { switchMode(false) },
                    )
                } else {
                    VideoCallScreen(
                        viewModel = viewModel,
                        onRequestMicPermissionAndTalk = talk,
                        onOpenRobotMode = { switchMode(true) },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.onAppResumed()
    }

    override fun onStart() {
        super.onStart()
        viewModel.onAppForegrounded()
    }

    override fun onPause() {
        super.onPause()
        viewModel.onAppPaused()
    }

    override fun onStop() {
        super.onStop()
        viewModel.onAppBackgrounded()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        viewModel.onTrimMemory(level)
    }
}
