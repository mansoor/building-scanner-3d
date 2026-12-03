package com.buildingscanner.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.buildingscanner.app.scan.ScanConfig
import com.buildingscanner.app.ui.AppTheme
import com.buildingscanner.app.ui.DetailScreen
import com.buildingscanner.app.ui.HomeScreen
import com.buildingscanner.app.ui.ScanScreen
import com.buildingscanner.app.ui.SettingsScreen

/** The screens of the app. */
sealed interface Screen {
    data object Home : Screen
    data object Settings : Screen
    data class Scan(val config: ScanConfig) : Screen
    data class Detail(val scanId: String) : Screen
}

/** The stack of open screens; survives the activity being rebuilt. */
class Navigator : ViewModel() {
    val stack = mutableStateListOf<Screen>(Screen.Home)

    fun open(screen: Screen) {
        stack.add(screen)
    }

    fun back() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    /** Replaces the top screen, for example the scan screen with the finished scan. */
    fun replace(screen: Screen) {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
        stack.add(screen)
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AppTheme { Root() } }
    }
}

@Composable
private fun Root(nav: Navigator = viewModel()) {
    val screen = nav.stack.last()
    // The scan screen handles Back itself (it asks before throwing a scan away).
    BackHandler(enabled = nav.stack.size > 1 && screen !is Screen.Scan) { nav.back() }
    // Each open screen keeps what it remembers (such as the chosen tab) while another screen is on top.
    val holder = rememberSaveableStateHolder()
    holder.SaveableStateProvider("${nav.stack.size}:$screen") {
        when (screen) {
            Screen.Home -> HomeScreen(
                onOpen = { nav.open(Screen.Detail(it)) },
                onNewScan = { nav.open(Screen.Scan(it)) },
                onSettings = { nav.open(Screen.Settings) },
            )
            Screen.Settings -> SettingsScreen(onBack = nav::back)
            is Screen.Scan -> ScanScreen(
                config = screen.config,
                onFinished = { nav.replace(Screen.Detail(it)) },
                onCancel = nav::back,
            )
            is Screen.Detail -> DetailScreen(
                scanId = screen.scanId,
                onBack = nav::back,
                onSettings = { nav.open(Screen.Settings) },
            )
        }
    }
}
