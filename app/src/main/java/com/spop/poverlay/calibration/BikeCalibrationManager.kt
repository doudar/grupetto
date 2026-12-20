package com.spop.poverlay.calibration

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.spop.poverlay.sensor.BoundBikeService
import com.spop.poverlay.sensor.interfaces.EquipmentProvider
import com.spop.poverlay.sensor.interfaces.EquipmentSensorInterface
import com.spop.poverlay.sensor.power.ExternalPowerReading
import com.spop.poverlay.sensor.v1new.getV1NewBinder
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

data class CalibrationUiState(val enabled: Boolean = false, val sampleCount: Int = 0,
    val fit: CalibrationFit? = null, val status: String = "Enable to collect steady riding data.",
    val baseline: List<Int> = emptyList(), val progress: CaptureProgress = CaptureProgress(),
    val frame: CalibrationFrame? = null, val pedalWatts: Int? = null,
    val mode: CalibrationMode = CalibrationMode.Guided, val resting: Boolean = false,
    val targets: List<CalibrationTarget> = emptyList(), val target: CalibrationTarget? = null,
    val recent: List<CalibrationSample> = emptyList(), val savedAt: Long = 0,
    // Keep the actual failure separate from routine pause/progress text until capture recovers.
    val error: String? = null)

internal fun CalibrationUiState.captureFailed(message: String) =
    copy(enabled = false, status = message, error = message)

internal fun CalibrationUiState.captureIdentityVerified() = copy(error = null)

class BikeCalibrationManager internal constructor(
    private val context: Context,
    private val readings: StateFlow<ExternalPowerReading?>,
    private val nativeEligible: Boolean,
    private val grupettoCalibration: GrupettoCalibrationManager? = null,
    private val equipment: () -> EquipmentSensorInterface?,
) {
    private val provider get() = equipment()?.status?.value?.takeIf { it.connected && it.calibrationAvailable }
        ?.provider?.takeIf { it.afferFree || (nativeEligible && it == EquipmentProvider.Affernet) }
    val supported get() = provider != null
    internal val boardSetupSupported get() = provider == EquipmentProvider.Affernet
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store = CalibrationStore(context.filesDir)
    private val preferences = context.getSharedPreferences("calibration-capture-settings", Context.MODE_PRIVATE)
    private val mutableSettings = MutableStateFlow(CalibrationCaptureSettings(
        preferences.getInt("settleSeconds", 3).coerceIn(0, 15),
        preferences.getInt("resistanceMovementPercent", 10).coerceIn(1, 100)))
    val settings = mutableSettings.asStateFlow()
    fun updateSettings(settings: CalibrationCaptureSettings) {
        preferences.edit().putInt("settleSeconds", settings.settleSeconds)
            .putInt("resistanceMovementPercent", settings.resistanceMovementPercent).apply()
        mutableSettings.value = settings
        resetWindow = true
    }
    private val streamSettingsStore = CalibrationStreamSettingsStore(context.getSharedPreferences("grupetto-stream-capture-settings", Context.MODE_PRIVATE))
    private val mutableStreamSettings = MutableStateFlow(streamSettingsStore.load())
    val streamSettings = mutableStreamSettings.asStateFlow()
    fun updateStreamSettings(settings: CalibrationStreamSettings) {
        streamSettingsStore.save(settings)
        mutableStreamSettings.value = settings
        resetWindow = true
    }
    private val mutableState = MutableStateFlow(CalibrationUiState())
    val state = mutableState.asStateFlow()
    private var capture: CalibrationCapture? = null
    private var collecting: Job? = null
    private var generation = 0
    private var storageHealthy = true
    private var guide: CalibrationGuide? = null
    private var resetWindow = false
    fun setMode(mode: CalibrationMode) {
        mutableState.value = mutableState.value.copy(mode = mode, resting = false)
        resetWindow = true
    }
    fun rest(resting: Boolean) { mutableState.value = mutableState.value.copy(resting = resting); resetWindow = true }
    fun easier() { guide?.easier(); rest(false) }
    fun harder() { guide?.harder(); rest(false) }
    fun skip() { guide?.skip(mutableState.value.target); rest(false) }
    fun selectTarget(target: CalibrationTarget) { guide?.selected = target.point to target.rpm; rest(false) }
    suspend fun savedCapture(): CalibrationCapture? { initialized.await(); return capture }
    private val initialized = scope.async {
            withContext(Dispatchers.IO) { runCatching { store.load() } }.fold(onSuccess = {
                capture = it
                grupettoCalibration?.restoreCaptureBike(it)
                if (it != null) mutableState.value = CalibrationUiState(sampleCount = it.samples.size,
                    fit = withContext(Dispatchers.Default) { CalibrationFitter.fit(it.baseline, it.samples.filter { s -> s.observation == null }) },
                    status = "Capture paused", baseline = it.baseline, recent = it.samples.takeLast(30))
            }, onFailure = {
                storageHealthy = false
                mutableState.value = CalibrationUiState().captureFailed("Saved capture is unreadable. Clear it to start again.")
            })
    }

    fun setEnabled(enabled: Boolean) {
        val source = provider
        val previous = collecting
        val token = ++generation
        previous?.cancel()
        collecting = scope.launch {
            previous?.join()
            initialized.await()
            if (!enabled) {
                grupettoCalibration?.record(false, null)
                mutableState.value = mutableState.value.copy(enabled = false, status = "Capture paused", frame = null, pedalWatts = null)
                context.stopService(android.content.Intent(context, CalibrationCaptureService::class.java))
                return@launch
            }
            if (com.spop.poverlay.sensor.power.freshExternalPower(readings.value, SystemClock.elapsedRealtime()) == null) {
                grupettoCalibration?.record(false, null)
                mutableState.value = mutableState.value.copy(enabled = false, status = "Connect a power meter to record")
                context.stopService(android.content.Intent(context, CalibrationCaptureService::class.java))
                return@launch
            }
            mutableState.value = mutableState.value.copy(enabled = true, status = "Reading the bike's calibration table…")
            var binding: BoundBikeService? = null
            var service: CalibrationService? = null
            var sharedReader: Job? = null
            try {
                Timber.tag("CalibrationCapture").i("Starting capture; savedEfforts=%d", capture?.samples?.size ?: 0)
                check(source != null && source == provider) { "Bike disconnected. Start a new capture." }
                check(storageHealthy) { "Saved capture is unreadable. Clear it before collecting." }
                val version: Long
                val baseline = if (source.afferFree) {
                    sharedReader = checkNotNull(equipment()).retainForCapture(this)
                    val model = checkNotNull(grupettoCalibration)
                    val bike = checkNotNull(model.afferFreeBike) {
                        "Load a calibration backup for this bike or connect with Affernet once to read its resistance table."
                    }
                    check(model.afferFreePosition != null) {
                        "AfferFree is not reporting the raw resistance needed for recording."
                    }
                    version = bike.serviceVersion
                    bike.baseline
                } else {
                    @Suppress("DEPRECATION")
                    val info = context.packageManager.getPackageInfo("com.onepeloton.affernetservice", 0)
                    @Suppress("DEPRECATION")
                    version = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
                    check(version == VerifiedV1Version) { "Calibration capture requires the verified Affernet 2.4.490 interface." }
                    binding = withTimeout(10000) { getV1NewBinder(context) }
                    val connection = CalibrationService(binding.binder)
                    service = connection
                    withContext(Dispatchers.IO) { connection.start(); connection.readTable() }
                }
                Timber.tag("CalibrationCapture").i("Subscribed to %s with %d baseline points", source.label, baseline.size)
                var window = CalibrationWindow(baseline, mutableSettings.value)
                val savedSamples = capture?.samples.orEmpty()
                val stream = grupettoCalibration?.let { withContext(Dispatchers.Default) {
                    CalibrationStream(baseline, savedSamples, mutableStreamSettings.value)
                } }
                val history = stream?.let { withContext(Dispatchers.Default) {
                    CalibrationRecordingHistory(baseline, savedSamples)
                } }
                var dirty = false
                var lastFlush = 0L
                var lastReplacement: CalibrationRollingReplacement? = null
                var guideCells = emptyList<CalibrationTarget>()
                var nextGuideRefresh = 0L
                suspend fun flush() {
                    val pending = capture ?: return
                    if (!dirty) return
                    withContext(NonCancellable) {
                        val fit = if (stream == null) withContext(Dispatchers.Default) { CalibrationFitter.fit(baseline, pending.samples) } else CalibrationFit(baseline, emptyList())
                        withContext(Dispatchers.IO) { store.save(pending, fit) }
                        grupettoCalibration?.accept(pending)
                        dirty = false; lastFlush = SystemClock.elapsedRealtime()
                    }
                }
                guide = null
                var nextTableRead = 0L
                try { while (isActive) {
                    val now = SystemClock.elapsedRealtime()
                    service?.failure?.let { error(it) }
                    if (service != null && now >= nextTableRead) {
                        check(withContext(Dispatchers.IO) { service.readTable() } == baseline) {
                            "Bike calibration changed. Clear this capture before collecting again."
                        }
                        nextTableRead = now + 30000
                    }
                    val frame = if (source.afferFree) {
                        val position = grupettoCalibration?.afferFreePosition
                        check(position == null || position.baseline == baseline) {
                            "Bike calibration changed. Start a new capture."
                        }
                        position?.frame
                    } else service?.frame
                    val pedal = readings.value
                    if (window.settings != mutableSettings.value) window = CalibrationWindow(baseline, mutableSettings.value)
                    stream?.updateSettings(mutableStreamSettings.value)
                    if (resetWindow) { window.reset(); stream?.reset(); resetWindow = false; nextGuideRefresh = 0L }
                    if (frame == null || now - frame.timestamp !in 0..1000 ||
                        pedal == null || now - pedal.timestamp !in 0..1500) {
                        window.reset(); stream?.reset()
                        if (dirty) flush()
                        mutableState.value = mutableState.value.copy(status = "Waiting for bike + pedals",
                            frame = null, pedalWatts = null, progress = stream?.progress ?: window.progress)
                    } else {
                        check(frame.powerSource == 1) { "Bike is not using sensor-board power. No tablet override will be changed." }
                        val identity = CalibrationCapture(frame.frameSerial, pedal.address, version, baseline, emptyList())
                        val previousCapture = capture
                        val mismatches = previousCapture?.let { calibrationCaptureMismatches(it, identity) }.orEmpty()
                        if (mismatches.isNotEmpty()) {
                            val changedPoints = baseline.indices.filter { previousCapture?.baseline?.getOrNull(it) != baseline[it] }
                            Timber.tag("CalibrationCapture").w("Capture identity mismatch: %s; savedEfforts=%d; changedBaselinePoints=%s",
                                mismatches.joinToString(), previousCapture?.samples?.size ?: 0, changedPoints.joinToString())
                        }
                        val current = resolveCalibrationCapture(previousCapture, identity)
                        if (mismatches.isNotEmpty()) Timber.tag("CalibrationCapture").i(
                            "Rebound empty capture to current metadata; no recorded efforts replaced")
                        mutableState.value = mutableState.value.captureIdentityVerified()
                        capture = current
                        if (guide == null) guide = CalibrationGuide(baseline, frame.ad)
                        if (mutableState.value.mode != CalibrationMode.Guided) {
                            guideCells = emptyList()
                        } else if (stream == null || now >= nextGuideRefresh) {
                            guideCells = withContext(Dispatchers.Default) { guide!!.cells(current.samples, streaming = stream != null) }
                            nextGuideRefresh = now + 5000
                        }
                        val cells = guideCells
                        val oldTarget = guide!!.target(cells)
                        mutableState.value = mutableState.value.copy(frame = frame, pedalWatts = pedal.watts,
                            baseline = baseline, targets = cells, target = oldTarget)
                        if (stream == null) check(current.samples.size < 3600) { "Capture is full. Review or clear the saved data." }
                        if (mutableState.value.resting) {
                            window.reset(); stream?.reset()
                            if (dirty) flush()
                            mutableState.value = mutableState.value.copy(status = "Recover · resume when ready", progress = stream?.progress ?: window.progress)
                            delay(1000)
                            continue
                        }
                        if (stream != null && history != null) {
                            val accepted = stream.add(frame, pedal.watts, pedal.timestamp, pedal.address, now, System.currentTimeMillis(),
                                grupettoCalibration?.flywheelTemperature?.temperatureAt(frame.timestamp))
                            if (accepted.isNotEmpty()) {
                                // Once admitted, finish staging this batch even if Pause arrives
                                // during background retention; finally then flushes every accepted pair.
                                withContext(NonCancellable) {
                                    val cell = checkNotNull(stream.progress.cell)
                                    withContext(Dispatchers.Default) {
                                        history.add(cell, accepted, now)
                                    }?.let { lastReplacement = it }
                                    capture = current.copy(samples = history.samples)
                                    dirty = true
                                }
                            }
                            val samples = capture!!.samples
                            val bucket = history.count(stream.progress.cell)
                            mutableState.value = mutableState.value.copy(sampleCount = samples.size,
                                status = stream.progress.phase.cue,
                                recent = if (accepted.isNotEmpty()) samples.takeLast(30) else mutableState.value.recent,
                                progress = stream.progress.copy(bucketSeconds = bucket, rollingReplacement = lastReplacement),
                                savedAt = if (accepted.isNotEmpty()) now else mutableState.value.savedAt)
                            if (dirty && (lastFlush == 0L || now - lastFlush >= 5000)) flush()
                            delay(250)
                            continue
                        }
                        val sample = window.add(frame, pedal.watts, pedal.timestamp, pedal.address, now, System.currentTimeMillis())
                        if (sample != null) {
                            val updated = current.copy(samples = current.samples + sample)
                            val fit = withContext(Dispatchers.Default) { CalibrationFitter.fit(baseline, updated.samples) }
                            // A pause must not leave memory behind a completed atomic save.
                            withContext(NonCancellable) {
                                withContext(Dispatchers.IO) { store.save(updated, fit) }
                                capture = updated
                                grupettoCalibration?.accept(updated)
                                Timber.tag("CalibrationCapture").i("Saved calibration effort; captureEfforts=%d", updated.samples.size)
                                val newCells = guide!!.cells(updated.samples)
                                val finishedTarget = oldTarget != null && !oldTarget.complete &&
                                    newCells.any { it.point == oldTarget.point && it.rpm == oldTarget.rpm && it.complete }
                                mutableState.value = mutableState.value.copy(sampleCount = updated.samples.size, fit = fit,
                                    status = "Effort saved", baseline = baseline, recent = updated.samples.takeLast(30),
                                    progress = window.progress, savedAt = SystemClock.elapsedRealtime(), targets = newCells,
                                    target = guide!!.target(newCells), resting = mutableState.value.mode == CalibrationMode.Guided && finishedTarget)
                            }
                        } else mutableState.value = mutableState.value.copy(status = window.progress.phase.cue,
                            progress = stream?.progress ?: window.progress)
                    }
                    delay(if (stream == null) 1000 else 250)
                } } finally { flush() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.tag("CalibrationCapture").e(e, "Capture stopped: %s", e.message)
                if (generation == token) mutableState.value = mutableState.value.captureFailed(
                    e.message ?: "Calibration capture stopped.")
            } finally {
                sharedReader?.cancel()
                withContext(NonCancellable + Dispatchers.IO) { runCatching { service?.close() }; binding?.close() }
                if (generation == token) {
                    mutableState.value = mutableState.value.copy(enabled = false)
                    withContext(NonCancellable) { grupettoCalibration?.record(false, null) }
                }
                if (generation == token) context.stopService(android.content.Intent(context, CalibrationCaptureService::class.java))
            }
        }
    }

    fun clear() {
        val previous = collecting
        ++generation
        previous?.cancel()
        collecting = scope.launch {
            previous?.join(); initialized.await()
            try {
                withContext(Dispatchers.IO) { store.clear() }
                capture = null
                grupettoCalibration?.restoreCaptureBike(null)
                guide = null
                grupettoCalibration?.record(false, null)
                storageHealthy = true
                mutableState.value = CalibrationUiState(status = "Saved capture cleared. Bike calibration is unchanged.")
            } catch (e: Exception) {
                mutableState.value = mutableState.value.captureFailed("Could not clear saved capture.")
            } finally {
                context.stopService(android.content.Intent(context, CalibrationCaptureService::class.java))
            }
        }
    }
    internal suspend fun stopIfCollecting() {
        if (collecting?.isActive == true) stop()
    }

    suspend fun stop() {
        ++generation
        collecting?.cancelAndJoin()
        grupettoCalibration?.record(false, null)
        mutableState.value = mutableState.value.copy(enabled = false, status = "Collection paused. Saved data retained.")
        context.stopService(android.content.Intent(context, CalibrationCaptureService::class.java))
    }
}
