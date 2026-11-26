package com.artempcode.offlinetube.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)

        vm.connectPlayer()
        setContent { OfflineTubeTheme { AppRoot(vm) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        // Долгое нажатие на плитку → настройки
        if (i?.action == "android.service.quicksettings.action.QS_TILE_PREFERENCES") vm.open(Screen.Settings)
    }
}

@Composable
fun AppRoot(vm: AppViewModel) {
    val screen = vm.screen
    val player by vm.player.collectAsState()

    BackHandler(enabled = vm.showNowPlaying) { vm.showNowPlaying = false }
    BackHandler(enabled = !vm.showNowPlaying && (screen is Screen.PlaylistDetail || screen is Screen.Login)) {
        vm.open(if (screen is Screen.Login) Screen.Account else Screen.Library)
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            bottomBar = {
                Column {
                    if (player.hasItems) MiniPlayer(vm)
                    if (screen !is Screen.Login) NavigationBar {
                        val tabs = listOf(
                            Triple(Screen.Library, "Библиотека", Icons.Default.LibraryMusic),
                            Triple(Screen.Account, "YouTube", Icons.Default.AccountCircle),
                            Triple(Screen.Settings, "Настройки", Icons.Default.Settings),
                        )
                        for ((target, label, icon) in tabs) {
                            val selected = screen == target || (target == Screen.Library && screen is Screen.PlaylistDetail)
                            NavigationBarItem(
                                selected = selected,
                                onClick = { vm.open(target) },
                                icon = { Icon(icon, null) },
                                label = { Text(label) },
                            )
                        }
                    }
                }
            }
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                when (screen) {
                    Screen.Library -> LibraryScreen(vm)
                    is Screen.PlaylistDetail -> PlaylistScreen(vm, screen.id)
                    Screen.Account -> AccountScreen(vm)
                    Screen.Login -> LoginScreen(vm)
                    Screen.Settings -> SettingsScreen(vm)
                }
            }
        }
        if (vm.showNowPlaying) NowPlayingScreen(vm)
    }
}
