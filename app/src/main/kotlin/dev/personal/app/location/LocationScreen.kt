package dev.personal.app.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@SuppressLint("MissingPermission")
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun LocationScreen(deviceId: String, onBack: () -> Unit, onPermissions: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val manager = remember(context) { context.getSystemService(LocationManager::class.java) }
    val store = remember(context, deviceId) { LocationHistoryStore(context.applicationContext, deviceId) }
    val scope = rememberCoroutineScope()
    var capture by remember { mutableStateOf(LocationCaptureState.STOPPED) }
    var listener by remember { mutableStateOf<LocationListener?>(null) }
    var history by remember { mutableStateOf<List<LocationPoint>>(emptyList()) }
    var saving by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var consent by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var precise by remember { mutableStateOf(false) }
    fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    fun stop(next: LocationCaptureState = LocationCaptureState.STOPPED) {
        val previous = listener
        listener = null
        capture = next
        if (previous != null) runCatching { manager.removeUpdates(previous) }
    }
    fun start() {
        consent = false
        error = null
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        precise = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        if (!precise && !granted(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            error = "Location permission is not allowed."
            return
        }
        if (!manager.isLocationEnabled) {
            error = "Android location services are off."
            return
        }
        stop()
        try {
            val providers = manager.getProviders(true).filter {
                it == LocationManager.NETWORK_PROVIDER || (precise && it == LocationManager.GPS_PROVIDER)
            }
            if (providers.isEmpty()) {
                error = "No permitted location provider is available."
                return
            }
            val updates = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (listener !== this || capture != LocationCaptureState.RUNNING || saving || !location.hasAccuracy()) return
                    if (!granted(Manifest.permission.ACCESS_FINE_LOCATION) && !granted(Manifest.permission.ACCESS_COARSE_LOCATION)) {
                        stop(LocationCaptureState.PAUSED)
                        error = "Location permission was removed."
                        return
                    }
                    if (precise && !granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
                        stop(LocationCaptureState.PAUSED)
                        error = "Precise location was removed. Start again to use approximate access."
                        return
                    }
                    val point = LocationPoint(location.latitude, location.longitude, location.accuracy, location.time, location.isMock)
                    if (!LocationPolicy.accept(point, System.currentTimeMillis(), history.lastOrNull()?.capturedAt ?: 0)) return
                    saving = true
                    scope.launch {
                        try { history = withContext(Dispatchers.IO) { store.append(point) } }
                        catch (failure: CancellationException) { throw failure }
                        catch (_: Exception) {
                            stop(LocationCaptureState.PAUSED)
                            error = "Location history could not be saved securely."
                        } finally { saving = false }
                    }
                }
                override fun onProviderDisabled(provider: String) {
                    if (listener === this) {
                        stop(LocationCaptureState.PAUSED)
                        error = "A location provider was disabled."
                    }
                }
                override fun onProviderEnabled(provider: String) = Unit
                @Deprecated("Legacy callback")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            }
            listener = updates
            capture = LocationCaptureState.RUNNING
            providers.forEach { manager.requestLocationUpdates(it, 15_000L, 5f, updates, Looper.getMainLooper()) }
        } catch (_: RuntimeException) {
            stop(LocationCaptureState.PAUSED)
            error = "Location capture could not start. Review permissions and Android location settings."
        }
    }
    LaunchedEffect(store) {
        try { history = withContext(Dispatchers.IO) { store.read() } }
        catch (failure: CancellationException) { throw failure }
        catch (_: Exception) { error = "Encrypted location history is unavailable or was cleared." }
        finally { loading = false }
    }
    DisposableEffect(lifecycle, manager) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) stop(LocationPolicy.onBackground(capture))
        }
        lifecycle.addObserver(observer)
        onDispose { stop(); lifecycle.removeObserver(observer) }
    }
    BackHandler { stop(); onBack() }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Location", style = MaterialTheme.typography.titleLarge) }, navigationIcon = {
            IconButton(onClick = { stop(); onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        }, actions = {
            IconButton(onClick = { stop(); onPermissions() }) { Icon(Icons.Default.Security, "Location permissions") }
            IconButton(onClick = {
                stop(LocationCaptureState.PAUSED)
                try { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                catch (_: RuntimeException) { error = "Android location settings could not be opened." }
            }) { Icon(Icons.Default.Settings, "Android location settings") }
        })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp).widthIn(max = 720.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(when (capture) {
                LocationCaptureState.RUNNING -> if (precise) "Capturing: precise allowed" else "Capturing: approximate only"
                LocationCaptureState.PAUSED -> "Paused"
                LocationCaptureState.STOPPED -> "Stopped"
            }, style = MaterialTheme.typography.titleMedium)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (loading || saving) LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                FilledIconButton(onClick = { consent = true }, enabled = !loading && !saving && capture != LocationCaptureState.RUNNING) {
                    Icon(Icons.Default.PlayArrow, if (capture == LocationCaptureState.PAUSED) "Resume location capture" else "Start location capture")
                }
                IconButton(onClick = { stop(LocationCaptureState.PAUSED) }, enabled = capture == LocationCaptureState.RUNNING) {
                    Icon(Icons.Default.Pause, "Pause location capture")
                }
                IconButton(onClick = { stop() }, enabled = capture != LocationCaptureState.STOPPED) { Icon(Icons.Default.Stop, "Stop location capture") }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { confirmClear = true }, enabled = !loading && !saving && history.isNotEmpty() && capture != LocationCaptureState.RUNNING) {
                    Icon(Icons.Default.Delete, "Delete location history")
                }
            }
            Text("History (${history.size}/${LocationPolicy.MAX_POINTS})", style = MaterialTheme.typography.titleMedium)
            if (!loading && history.isEmpty()) Text("No saved locations.")
            history.asReversed().forEach { point ->
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SelectionContainer { Text(String.format(Locale.ROOT, "%.5f, %.5f", point.latitude, point.longitude)) }
                    Text("${if (point.simulated) "Simulated | " else ""}Accuracy ${point.accuracyMeters.toInt()} m | ${DateFormat.getDateTimeInstance().format(Date(point.capturedAt))}",
                        style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
            }
        }
    }
    if (consent) AlertDialog(onDismissRequest = { consent = false }, title = { Text("Start location capture?") },
        text = { Text("Collect location while this screen is active and save encrypted history on this device? No location is uploaded. Leaving the screen pauses capture.") },
        confirmButton = { TextButton(onClick = ::start) { Text("Start") } },
        dismissButton = { TextButton(onClick = { consent = false }) { Text("Cancel") } })
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("Delete local location history?") },
        confirmButton = { TextButton(onClick = {
            confirmClear = false
            saving = true
            scope.launch {
                try { withContext(Dispatchers.IO) { store.clear() }; history = emptyList(); error = null }
                catch (failure: CancellationException) { throw failure }
                catch (_: Exception) { error = "Location history could not be deleted." }
                finally { saving = false }
            }
        }) { Text("Delete") } }, dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } })
}