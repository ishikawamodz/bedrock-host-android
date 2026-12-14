package com.ishikawamodz.bedrockhost.ui.oled

import android.app.Activity
import android.content.Context
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.ui.components.formatClockTime
import com.ishikawamodz.bedrockhost.ui.components.formatDurationMinutes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

const val OLED_AUTO_BLACKOUT_MS = 6_000L
const val OLED_BACK_CONFIRM_WINDOW_MS = 2_000L

object OledBurnInShiftCalculator {
    private val SHIFT_OFFSETS_DP: List<Pair<Int, Int>> = listOf(
        0 to 0,
        8 to -6,
        -10 to -4,
        6 to 8,
        -8 to 10,
        12 to 2,
        -6 to -10,
        4 to 6,
    )

    fun offsetDpForStep(step: Int): Pair<Int, Int> {
        val idx = Math.floorMod(step, SHIFT_OFFSETS_DP.size)
        return SHIFT_OFFSETS_DP[idx]
    }
}

@Immutable
data class OledDisplayState(
    val detailsVisible: Boolean = true,
    val shiftStep: Int = 0,
    val wakeToken: Int = 0,
    val isHoldingExit: Boolean = false,
    val backHintVisible: Boolean = false,
    val lastBackPressEpochMs: Long? = null,
)

enum class OledGestureAction {
    NONE,
    WAKE_HUD,
    EXIT_OLED,
}

object OledDisplayController {

    fun initialState(): OledDisplayState = OledDisplayState()

    fun onAutoBlackoutElapsed(state: OledDisplayState): OledDisplayState {
        if (!state.detailsVisible || state.isHoldingExit) return state
        return state.copy(
            detailsVisible = false,
            backHintVisible = false,
            lastBackPressEpochMs = null,
        )
    }

    fun onDoubleTap(state: OledDisplayState): Pair<OledDisplayState, OledGestureAction> {
        return if (!state.detailsVisible) {
            state.copy(
                detailsVisible = true,
                shiftStep = state.shiftStep + 1,
                wakeToken = state.wakeToken + 1,
                backHintVisible = false,
            ) to OledGestureAction.WAKE_HUD
        } else {
            state to OledGestureAction.EXIT_OLED
        }
    }

    fun onSustainedPerfInteracted(state: OledDisplayState): OledDisplayState {
        return state.copy(
            detailsVisible = true,
            wakeToken = state.wakeToken + 1,
        )
    }

    fun onHoldExitChanged(
        state: OledDisplayState,
        holding: Boolean,
    ): OledDisplayState {
        return if (holding) {
            state.copy(isHoldingExit = true)
        } else {
            state.copy(
                isHoldingExit = false,
                wakeToken = state.wakeToken + 1,
            )
        }
    }

    fun onBackPressed(
        state: OledDisplayState,
        nowEpochMs: Long,
        confirmWindowMs: Long = OLED_BACK_CONFIRM_WINDOW_MS,
    ): Pair<OledDisplayState, OledGestureAction> {
        val prev = state.lastBackPressEpochMs
        if (prev != null && nowEpochMs >= prev && (nowEpochMs - prev) <= confirmWindowMs) {
            return state to OledGestureAction.EXIT_OLED
        }
        val wasAsleep = !state.detailsVisible
        val next = state.copy(
            detailsVisible = true,
            shiftStep = if (wasAsleep) state.shiftStep + 1 else state.shiftStep,
            wakeToken = state.wakeToken + 1,
            backHintVisible = true,
            lastBackPressEpochMs = nowEpochMs,
        )
        return next to OledGestureAction.WAKE_HUD
    }

    fun onBackHintExpired(state: OledDisplayState): OledDisplayState {
        if (!state.backHintVisible) return state
        return state.copy(backHintVisible = false)
    }
}

@Immutable
data class OledDeskHostUiState(
    val serverName: String,
    val statusText: String,
    val onlinePlayers: Int,
    val maxPlayers: Int,
    val startedAtEpochMs: Long?,
    val sustainedPerformanceSupported: Boolean,
    val sustainedPerformanceEnabled: Boolean,
)

private val OledDimText = Color(0xFF333333)
private val OledDimBorder = Color(0xFF1F1F1F)
private val OledDimSurface = Color(0xFF0A0A0A)

/**
 * OLED Desk Host Mode wiring composable.
 *
 * Strictly zero hardware telemetry polling. Manages window keep-screen-on,
 * minimum `0.01f` brightness, optional sustained performance mode (when supported),
 * immersive system bars, 6-second auto-blackout, pocket-safe double-tap wake/exit,
 * and clean restoration on exit.
 */
@Composable
fun OledDeskHostScreen(
    serverName: String,
    serverState: ServerState,
    sustainedPerformancePreferred: Boolean,
    onToggleSustainedPerformance: (Boolean) -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    leanHostModeEnabled: Boolean = false,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val window = remember(context) { (context as? Activity)?.window }
    val sustainedSupported = remember(context) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.isSustainedPerformanceModeSupported == true
    }

    val latestOnExit by rememberUpdatedState(onExit)
    var displayState by remember { mutableStateOf(OledDisplayController.initialState()) }
    var nowMinuteTick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var sessionSustainedOverride by remember { mutableStateOf<Boolean?>(null) }
    val effectiveSustainedPerformance = sessionSustainedOverride
        ?: (sustainedPerformancePreferred || leanHostModeEnabled)

    LaunchedEffect(
        lifecycleOwner,
        displayState.detailsVisible,
        displayState.isHoldingExit,
        displayState.wakeToken,
    ) {
        if (displayState.detailsVisible && !displayState.isHoldingExit) {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                delay(OLED_AUTO_BLACKOUT_MS)
                displayState = OledDisplayController.onAutoBlackoutElapsed(displayState)
            }
        }
    }

    BackHandler {
        val (nextState, action) = OledDisplayController.onBackPressed(
            state = displayState,
            nowEpochMs = System.currentTimeMillis(),
        )
        if (action == OledGestureAction.EXIT_OLED) {
            latestOnExit()
        } else {
            displayState = nextState
            nowMinuteTick = System.currentTimeMillis()
        }
    }

    LaunchedEffect(displayState.backHintVisible, displayState.lastBackPressEpochMs) {
        if (displayState.backHintVisible) {
            delay(2_200L)
            displayState = OledDisplayController.onBackHintExpired(displayState)
        }
    }

    DisposableEffect(window, view, sustainedSupported) {
        val currentWindow = window
        if (currentWindow == null) {
            onDispose {}
        } else {
            val prevBrightness = currentWindow.attributes.screenBrightness
            val hadKeepScreenOn =
                (currentWindow.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0

            currentWindow.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            currentWindow.attributes = currentWindow.attributes.apply {
                screenBrightness = 0.01f
            }

            val controller = WindowCompat.getInsetsController(currentWindow, view)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())

            onDispose {
                currentWindow.attributes = currentWindow.attributes.apply {
                    screenBrightness = prevBrightness
                }
                if (!hadKeepScreenOn) {
                    currentWindow.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                if (sustainedSupported) {
                    runCatching { currentWindow.setSustainedPerformanceMode(false) }
                }
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    LaunchedEffect(window, sustainedSupported, effectiveSustainedPerformance) {
        if (window != null && sustainedSupported) {
            runCatching { window.setSustainedPerformanceMode(effectiveSustainedPerformance) }
        }
    }

    val statusText = when (serverState) {
        ServerState.Stopped -> "STOPPED"
        is ServerState.Preparing -> "PREPARING"
        ServerState.Starting -> "STARTING"
        is ServerState.Running -> "ONLINE"
        ServerState.Stopping -> "STOPPING"
        is ServerState.Failed -> "FAILED"
    }
    val runningState = serverState as? ServerState.Running
    val uiState = OledDeskHostUiState(
        serverName = serverName,
        statusText = statusText,
        onlinePlayers = runningState?.onlinePlayers ?: 0,
        maxPlayers = runningState?.maxPlayers ?: 0,
        startedAtEpochMs = runningState?.startedAtEpochMs,
        sustainedPerformanceSupported = sustainedSupported,
        sustainedPerformanceEnabled = effectiveSustainedPerformance,
    )

    OledDeskHostContent(
        state = uiState,
        displayState = displayState,
        nowMinuteTick = nowMinuteTick,
        onDoubleTap = {
            val (nextState, action) = OledDisplayController.onDoubleTap(displayState)
            when (action) {
                OledGestureAction.WAKE_HUD -> {
                    displayState = nextState
                    nowMinuteTick = System.currentTimeMillis()
                }
                OledGestureAction.EXIT_OLED -> latestOnExit()
                OledGestureAction.NONE -> Unit
            }
        },
        onHoldExitChanged = { holding ->
            displayState = OledDisplayController.onHoldExitChanged(displayState, holding)
        },
        onToggleSustainedPerformance = { enabled ->
            displayState = OledDisplayController.onSustainedPerfInteracted(displayState)
            sessionSustainedOverride = enabled
            onToggleSustainedPerformance(enabled)
        },
        onExit = onExit,
        modifier = modifier,
    )
}

@Composable
fun OledDeskHostContent(
    state: OledDeskHostUiState,
    displayState: OledDisplayState,
    nowMinuteTick: Long,
    onDoubleTap: () -> Unit,
    onHoldExitChanged: (Boolean) -> Unit,
    onToggleSustainedPerformance: (Boolean) -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var holdProgress by remember { mutableFloatStateOf(0f) }
    val holdScope = rememberCoroutineScope()
    val latestOnDoubleTap by rememberUpdatedState(onDoubleTap)
    val latestOnHoldExitChanged by rememberUpdatedState(onHoldExitChanged)
    val latestOnExit by rememberUpdatedState(onExit)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { latestOnDoubleTap() },
                )
            },
    ) {
        AnimatedVisibility(
            visible = displayState.detailsVisible,
            enter = fadeIn(animationSpec = tween(220)),
            exit = fadeOut(animationSpec = tween(500)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(24.dp),
            ) {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .offset {
                            val (dx, dy) = OledBurnInShiftCalculator.offsetDpForStep(displayState.shiftStep)
                            IntOffset(dx.dp.roundToPx(), dy.dp.roundToPx())
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        text = state.serverName.uppercase(),
                        style = BedrockNumericStyles.titleNumeric.copy(
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 1.5.sp,
                        ),
                        color = OledDimText,
                    )

                    Text(
                        text = state.statusText,
                        style = BedrockNumericStyles.displayNumeric.copy(
                            fontSize = 36.sp,
                            letterSpacing = 2.sp,
                        ),
                        color = OledDimText,
                    )

                    val playerLine = if (state.maxPlayers > 0) {
                        "PLAYERS  ${state.onlinePlayers}/${state.maxPlayers}"
                    } else {
                        "PLAYERS  --"
                    }
                    Text(
                        text = playerLine,
                        style = BedrockNumericStyles.titleNumeric,
                        color = OledDimText,
                    )

                    val startedMs = state.startedAtEpochMs
                    val timeLine = if (startedMs != null) {
                        val elapsed = formatDurationMinutes((nowMinuteTick - startedMs).coerceAtLeast(0L))
                        "STARTED ${formatClockTime(startedMs)}  •  $elapsed"
                    } else {
                        "IDLE  •  NO ACTIVE SESSION"
                    }
                    Text(
                        text = timeLine,
                        style = BedrockNumericStyles.bodyNumeric,
                        color = OledDimText,
                    )

                    if (state.sustainedPerformanceSupported) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = OledDimSurface,
                            border = BorderStroke(1.dp, OledDimBorder),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = "Sustained Perf",
                                    style = BedrockNumericStyles.labelNumeric,
                                    color = OledDimText,
                                )
                                Switch(
                                    checked = state.sustainedPerformanceEnabled,
                                    onCheckedChange = onToggleSustainedPerformance,
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = OledDimText,
                                        checkedTrackColor = Color(0xFF1A1A1A),
                                        uncheckedThumbColor = Color(0xFF262626),
                                        uncheckedTrackColor = Color(0xFF101010),
                                        uncheckedBorderColor = OledDimBorder,
                                    ),
                                )
                            }
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (displayState.backHintVisible) {
                        Text(
                            text = "Press back again or double-tap to exit",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = OledDimText,
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = OledDimSurface,
                        border = BorderStroke(1.dp, OledDimBorder),
                        modifier = Modifier.pointerInput(Unit) {
                            detectTapGestures(
                                onDoubleTap = { latestOnDoubleTap() },
                                onPress = {
                                    latestOnHoldExitChanged(true)
                                    val job = holdScope.launch {
                                        val steps = 24
                                        val stepDelayMs = 50L
                                        for (i in 1..steps) {
                                            delay(stepDelayMs)
                                            holdProgress = i.toFloat() / steps.toFloat()
                                        }
                                        latestOnExit()
                                    }
                                    try {
                                        tryAwaitRelease()
                                    } finally {
                                        job.cancel()
                                        holdProgress = 0f
                                        latestOnHoldExitChanged(false)
                                    }
                                },
                            )
                        },
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "DOUBLE-TAP TO EXIT • HOLD TO EXIT",
                                style = BedrockNumericStyles.labelNumeric,
                                color = OledDimText,
                            )
                            Text(
                                text = "Auto-hides to pure black in 6s",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = OledDimText,
                            )
                            if (holdProgress > 0f) {
                                LinearProgressIndicator(
                                    progress = { holdProgress },
                                    modifier = Modifier
                                        .fillMaxWidth(0.55f)
                                        .height(3.dp),
                                    color = OledDimText,
                                    trackColor = Color(0xFF141414),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
