package com.spop.poverlay.sensor.interfaces

import android.content.Context
import android.database.ContentObserver
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import org.afferfree.AuroraReader
import org.afferfree.EquipmentEvent
import org.afferfree.Machine
import org.afferfree.Reading
import org.afferfree.client.AfferFree

/** Both routes depend on the same confirmed platform. A tablet model or USB ID is insufficient. */
internal class AuroraTelemetry(
    val preferInstalled: Boolean, val confirmed: Flow<Boolean>, val stock: Flow<Reading>,
)

internal fun Context.auroraTelemetry(preferInstalled: Boolean): AuroraTelemetry {
    val changes = callbackFlow {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) { trySend(Unit) }
        }
        try {
            for (key in listOf(Machine.PLATFORM, Machine.VARIANT)) {
                contentResolver.registerContentObserver(Settings.Global.getUriFor(key), false, observer)
            }
            trySend(Unit)
            awaitClose()
        } finally {
            contentResolver.unregisterContentObserver(observer)
        }
    }.conflate().map { AuroraReader.identified(this) }
    val readings = flow {
        AuroraReader.open(this@auroraTelemetry).use { reader ->
            while (currentCoroutineContext().isActive) {
                emit(runInterruptible { reader.next() }.reading())
            }
        }
    }
    return AuroraTelemetry(preferInstalled, changes, readings)
}

// Allow cold startup, then expire against the original receipt time even when Binder was busy.
// A timeout or disconnect cancels the subscription before switching providers.
internal fun Flow<EquipmentEvent>.freshAurora(): Flow<Reading> = flow {
    coroutineScope {
        val packets = this@freshAurora.buffer(0).produceIn(this)
        var deadline = SystemClock.elapsedRealtime() + 6_000
        while (isActive) {
            val event = withTimeout(deadline - SystemClock.elapsedRealtime()) { packets.receive() }
            check(event is Reading && event.aurora != null) { "Expected Tread+ readings" }
            deadline = event.aurora.receivedMs() + AfferFree.AURORA_MAX_AGE_MS
            check(SystemClock.elapsedRealtime() < deadline) { "Tread+ readings timed out" }
            emit(event)
        }
    }
}
