package com.spop.poverlay.sensor.metrics

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Parcel
import com.spop.poverlay.sensor.discovery.knownNonBikePlatform
import com.spop.poverlay.util.readPelotonPlatform
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import timber.log.Timber

internal object WorkoutMetrics {
    const val PACKAGE_NAME = "com.onepeloton.workoutservices.app"
    const val ACTION = "com.onepeloton.workoutservices.metrics.IMetricsServiceInterface"
    const val PERMISSION = "com.onepeloton.permission.METRICS_SERVICE"
    private const val REGISTER = 3
    private const val UNREGISTER = 4

    fun intent() = Intent(ACTION).setPackage(PACKAGE_NAME)

    fun available(context: Context): Boolean {
        val platform = readPelotonPlatform(context)
        if (knownNonBikePlatform(platform) || platform?.trim()?.substringBefore('-').equals("titan", true)) return false
        return accessible(context)
    }

    internal fun accessible(context: Context): Boolean {
        val pm = context.packageManager
        val info = pm.resolveService(intent(), 0)?.serviceInfo ?: return false
        if (info.packageName != PACKAGE_NAME || !info.enabled || !info.exported) return false
        if (info.permission != null && pm.checkPermission(info.permission, context.packageName) != PackageManager.PERMISSION_GRANTED)
            throw SecurityException("MetricsService access denied")
        return true
    }

    // A blocking Binder transaction cannot be cancelled. Keep it off the descriptor worker so a
    // stuck service cannot block the next provider. A late registration is followed by its cleanup.
    private val worker = ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(1))

    private class Subscription(val service: IBinder, val code: Int, val callback: IBinder) : Runnable {
        private val done = CompletableDeferred<Unit>()

        suspend fun send() {
            worker.execute(this)
            withTimeout(1_500) { done.await() }
        }

        override fun run() {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(ACTION)
                data.writeStrongBinder(callback)
                check(service.transact(code, data, reply, 0))
                reply.readException()
                done.complete(Unit)
            } catch (e: Exception) {
                done.completeExceptionally(e)
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }

    /** Listen to an existing stream only. Its workout and hardware state belong to Peloton. */
    suspend fun listen(service: IBinder, read: suspend (MetricsSensor) -> Unit) {
        val sensor = MetricsSensor()
        withCallback(service, sensor.callback) { read(sensor) }
    }

    internal suspend fun withCallback(service: IBinder, callback: MetricsCallback, read: suspend () -> Unit) {
        val registration = Subscription(service, REGISTER, callback)
        try {
            registration.send()
            read()
        } finally {
            callback.detach()
            // A previous teardown may still be blocking the worker. Never leave a queued
            // registration that could run after this session has unbound.
            if (!worker.remove(registration)) withContext(NonCancellable) {
                try {
                    Subscription(service, UNREGISTER, callback).send()
                } catch (e: Exception) {
                    Timber.w(e, "Could not unregister MetricsService listener")
                }
            }
        }
    }
}
