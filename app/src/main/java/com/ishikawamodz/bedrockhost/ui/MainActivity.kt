package com.ishikawamodz.bedrockhost.ui

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.ishikawamodz.bedrockhost.BedrockHostApplication
import com.ishikawamodz.bedrockhost.core.theme.BedrockHostTheme
import com.ishikawamodz.bedrockhost.ui.navigation.HostRootScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        val appContainer = (application as BedrockHostApplication).appContainer
        setContent {
            BedrockHostTheme {
                HostRootScreen(appContainer = appContainer)
            }
        }
    }
}
