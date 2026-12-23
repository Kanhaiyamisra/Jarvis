package io.github.kanhaiyamisra.jarvis

import android.content.ComponentCallbacks2
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.github.kanhaiyamisra.jarvis.hardware.CpuTopology
import io.github.kanhaiyamisra.jarvis.hardware.MemoryTelemetry
import io.github.kanhaiyamisra.jarvis.runtime.RuntimeManager
import io.github.kanhaiyamisra.jarvis.ui.DiagnosticScreen
import io.github.kanhaiyamisra.jarvis.ui.DiagnosticUiState
import io.github.kanhaiyamisra.jarvis.ui.theme.JarvisTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var runtimeManager: RuntimeManager
    private var uiState by mutableStateOf<DiagnosticUiState?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        runtimeManager = RuntimeManager.fromContext(this)
        val initialState = DiagnosticUiState(
            topology = CpuTopology.detect(),
            memory = MemoryTelemetry.snapshot(this),
            nativeLibDir = applicationInfo.nativeLibraryDir
        )
        uiState = initialState

        setContent {
            val state = uiState ?: initialState
            val scope = rememberCoroutineScope()

            // Honest 2-second /proc/meminfo telemetry refresh
            LaunchedEffect(Unit) {
                while (isActive) {
                    val live = MemoryTelemetry.snapshot(this@MainActivity)
                    uiState = uiState?.copy(memory = live)
                    delay(2_000L)
                }
            }

            JarvisTheme(themeMode = state.themeMode) {
                DiagnosticScreen(
                    state = state,
                    onThemeModeChange = { mode ->
                        uiState = uiState?.copy(themeMode = mode)
                    },
                    onRunSelfTest = {
                        uiState = uiState?.copy(isRunningSelfTest = true)
                        scope.launch {
                            val results = runtimeManager.runSelfTest()
                            uiState = uiState?.copy(
                                isRunningSelfTest = false,
                                selfTestResults = results
                            )
                        }
                    }
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            uiState = uiState?.copy(
                trimWarning = "Android signaled memory pressure (onTrimMemory level=$level)"
            )
        }
    }
}
