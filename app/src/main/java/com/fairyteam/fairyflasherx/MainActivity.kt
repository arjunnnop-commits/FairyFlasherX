package com.fairyteam.fairyflasherx

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.fairyteam.fairyflasherx.ui.AboutScreen
import com.fairyteam.fairyflasherx.ui.AdbScreen
import com.fairyteam.fairyflasherx.ui.BusyCard
import com.fairyteam.fairyflasherx.ui.Blue
import com.fairyteam.fairyflasherx.ui.LocalFairy
import com.fairyteam.fairyflasherx.ui.Palettes
import com.fairyteam.fairyflasherx.ui.ThemesScreen
import com.fairyteam.fairyflasherx.ui.DevicesScreen
import com.fairyteam.fairyflasherx.ui.FastbootScreen
import com.fairyteam.fairyflasherx.ui.GlassBackground
import com.fairyteam.fairyflasherx.ui.GuideScreen
import com.fairyteam.fairyflasherx.ui.HashVerifierDialog
import com.fairyteam.fairyflasherx.ui.HomeScreen
import com.fairyteam.fairyflasherx.ui.LogDialog
import com.fairyteam.fairyflasherx.ui.Muted
import com.fairyteam.fairyflasherx.ui.RomScreen
import com.fairyteam.fairyflasherx.ui.Screen
import com.fairyteam.fairyflasherx.ui.SplashScreen
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val vm: FlasherViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        setContent { FairyApp(vm) }
    }

    override fun onStart() {
        super.onStart()
        DynamicIslandOverlay.setAppInForeground(this, true)
    }

    override fun onStop() {
        super.onStop()
        DynamicIslandOverlay.setAppInForeground(this, false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == FlashForegroundService.ACTION_STOP) {
            vm.stop()
        } else {
            vm.scan()
        }
    }
}

@Composable
fun FairyApp(vm: FlasherViewModel) {
    val activity = LocalContext.current as ComponentActivity
    val prefs = remember { activity.getSharedPreferences("fairy_prefs", Context.MODE_PRIVATE) }
    var themeId by remember { mutableStateOf(prefs.getString("theme", "liquid") ?: "liquid") }
    val palette = Palettes.byId(themeId)
    var decorOn by remember { mutableStateOf(prefs.getBoolean("decor", true)) }

    var showSplash by rememberSaveable { mutableStateOf(true) }
    var screen by rememberSaveable { mutableStateOf(Screen.Home) }
    var romTab by rememberSaveable { mutableStateOf(0) }

    val reqNotif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            if (!prefs.getBoolean("asked_notif", false)) {
                prefs.edit().putBoolean("asked_notif", true).apply()
                try {
                    reqNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
                } catch (_: Exception) {
                }
            }
        }
    }

    LaunchedEffect(showSplash) {
        if (showSplash) {
            delay(2650)
            showSplash = false
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            vm.scan()
            delay(1500)
        }
    }

    // status / navigation bar icons follow the theme (splash is dark)
    val darkBars = showSplash || palette.dark
    DisposableEffect(darkBars) {
        activity.enableEdgeToEdge(
            statusBarStyle = if (darkBars) SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
            navigationBarStyle = if (darkBars) SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        )
        onDispose { }
    }

    val scheme = if (palette.dark) {
        darkColorScheme(
            primary = palette.accent, onPrimary = Color.White, secondary = palette.accent2,
            background = palette.bg.first(), surface = palette.dialog, onSurface = palette.ink,
            onSurfaceVariant = palette.muted, surfaceContainer = palette.dialog, surfaceContainerHigh = palette.dialog,
            surfaceContainerHighest = palette.dialog, outline = palette.muted
        )
    } else {
        lightColorScheme(
            primary = palette.accent, onPrimary = Color.White, secondary = palette.accent2,
            background = palette.bg.first(), surface = palette.dialog, onSurface = palette.ink,
            onSurfaceVariant = palette.muted, surfaceContainer = palette.dialog, surfaceContainerHigh = palette.dialog,
            surfaceContainerHighest = palette.dialog, outline = palette.muted
        )
    }

    CompositionLocalProvider(LocalFairy provides palette, com.fairyteam.fairyflasherx.ui.LocalDecorOn provides decorOn) {
        MaterialTheme(colorScheme = scheme) {
            AnimatedContent(
                targetState = showSplash,
                transitionSpec = { fadeIn(tween(380)) togetherWith fadeOut(tween(300)) },
                label = "root"
            ) { splash ->
                if (splash) {
                    SplashScreen()
                } else {
                    BackHandler(enabled = screen != Screen.Home) {
                        screen = if (screen == Screen.Themes) Screen.About else Screen.Home
                    }
                    GlassBackground(animate = !vm.busy) {
                        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                            Box(Modifier.weight(1f)) {
                                AnimatedContent(
                                    targetState = screen,
                                    transitionSpec = { fadeIn(tween(240)) togetherWith fadeOut(tween(160)) },
                                    label = "screen"
                                ) { s ->
                                    when (s) {
                                        Screen.Home -> HomeScreen(vm) { screen = it }
                                        Screen.Adb -> AdbScreen(vm) { screen = Screen.Home }
                                        Screen.Fastboot -> FastbootScreen(vm, { screen = Screen.Home }) {
                                            romTab = 0
                                            screen = Screen.Rom
                                        }
                                        Screen.Rom -> RomScreen(vm, romTab, { romTab = it }) { screen = Screen.Home }
                                        Screen.Devices -> DevicesScreen(vm, { screen = Screen.Home }) { screen = Screen.Guide }
                                        Screen.Guide -> GuideScreen { screen = Screen.Home }
                                        Screen.About -> AboutScreen({ screen = Screen.Home }, { screen = Screen.Themes }) { screen = Screen.Guide }
                                        Screen.Themes -> ThemesScreen(themeId, { id ->
                                            themeId = id
                                            prefs.edit().putString("theme", id).apply()
                                            DynamicIslandOverlay.refreshThemeIfVisible(activity)
                                        }, decorOn, { on ->
                                            decorOn = on
                                            prefs.edit().putBoolean("decor", on).apply()
                                        }) { screen = Screen.Home }
                                    }
                                }
                            }
                            if (vm.busy) BusyCard(vm)
                            BottomBar(screen) { screen = it }
                        }
                        if (vm.showLog) LogDialog(vm)
                        if (vm.showHashDialog) HashVerifierDialog(vm)
                    }
                }
            }
        }
    }
}

@Composable
fun BottomBar(current: Screen, onSelect: (Screen) -> Unit) {
    NavigationBar(containerColor = LocalFairy.current.bar) {
        val items = listOf(
            Triple(Screen.Home, "Home", Icons.Default.Home),
            Triple(Screen.Adb, "ADB", Icons.Default.Terminal),
            Triple(Screen.Fastboot, "Fastboot", Icons.Default.FlashOn),
            Triple(Screen.Rom, "ROM", Icons.Default.Memory)
        )
        for ((target, label, icon) in items) {
            NavigationBarItem(
                selected = current == target,
                onClick = { onSelect(target) },
                icon = {
                    val pop by androidx.compose.animation.core.animateFloatAsState(
                        if (current == target) 1.22f else 1f,
                        androidx.compose.animation.core.spring(androidx.compose.animation.core.Spring.DampingRatioMediumBouncy, androidx.compose.animation.core.Spring.StiffnessLow),
                        label = "navPop"
                    )
                    Icon(icon, null, modifier = Modifier.graphicsLayer { scaleX = pop; scaleY = pop })
                },
                label = { Text(label) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = Blue,
                    selectedTextColor = Blue,
                    indicatorColor = Blue.copy(alpha = 0.16f),
                    unselectedIconColor = Muted,
                    unselectedTextColor = Muted
                )
            )
        }
    }
}
