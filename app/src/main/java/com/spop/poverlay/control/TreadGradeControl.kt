package com.spop.poverlay.control

import com.spop.poverlay.ble.FitnessMachineConstants.FitnessMachineControlPointProcedure as Op
import com.spop.poverlay.ble.FitnessMachineConstants.FitnessMachineControlPointResultCode as Result
import com.spop.poverlay.ble.FitnessMachineConstants.FitnessMachineStatus as Status
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Absolute incline in tenths of a percent. Each request is applied once. */
class TreadGradeControl(
    val maxTenths: Int,
    val stepTenths: Int,
    private val applyGrade: ((Int) -> Boolean)? = null
) {
    init {
        require(maxTenths in 1..Short.MAX_VALUE && stepTenths in 1..maxTenths && maxTenths % stepTenths == 0)
    }

    class Request internal constructor(val client: String) {
        internal val decision = CompletableDeferred<Boolean>()
        val label: String get() = if (client.startsWith("ble:"))
            "Bluetooth · ${client.substringAfter(':').substringBefore('#')}"
        else "DirCon · ${client.substringAfter(':').substringBefore('#').removePrefix("/")}"
    }

    val canSetGrade get() = applyGrade != null
    private val pending = MutableStateFlow<Request?>(null)
    val request = pending.asStateFlow()
    private val approved = MutableStateFlow<Request?>(null)
    val controller = approved.asStateFlow()
    private var paused = false
    private var moving = false

    /** Only the server creates requests. Console decisions refer to the exact pending request. */
    @Synchronized fun beginRequest(client: String): Request? {
        if (approved.value != null || pending.value != null) return null
        return Request(client).also { pending.value = it }
    }

    @Synchronized fun decide(request: Request, allow: Boolean) {
        if (pending.value !== request) return
        pending.value = null
        if (allow) approved.value = request
        request.decision.complete(allow)
    }

    @Synchronized fun endWorkout() {
        pending.value?.let { decide(it, false) }
        approved.value = null
        paused = false
        moving = false
    }

    @Synchronized fun beltMoving(value: Boolean) {
        if (moving && !value) endWorkout()
        moving = value
    }

    val rangeBytes: ByteArray get() = byteArrayOf(0, 0, maxTenths.toByte(), (maxTenths shr 8).toByte(),
        stepTenths.toByte(), (stepTenths shr 8).toByte())

    @Synchronized fun localGrade(tenths: Int): Boolean = valid(tenths) && applyGrade?.invoke(tenths) == true

    private fun valid(tenths: Int) = tenths in 0..maxTenths && tenths % stepTenths == 0

    @Synchronized fun disconnect(client: String) {
        if (client == approved.value?.client || client == pending.value?.client) endWorkout()
    }

    @Synchronized fun disconnectTransport(prefix: String) {
        if (pending.value?.client?.startsWith(prefix) == true ||
            approved.value?.client?.startsWith(prefix) == true) endWorkout()
    }

    @Synchronized fun procedure(client: String, bytes: ByteArray): BikeControl.Reply {
        val op = bytes.firstOrNull()?.toInt() ?: return BikeControl.Reply(Result.InvalidParameter)
        val length = when (op) {
            Op.RequestControl, Op.Reset, Op.StartOrResume -> 1
            Op.StopOrPause -> 2
            Op.SetTargetInclination -> 3
            else -> return BikeControl.Reply(Result.OpCodeNotSupported)
        }
        if (bytes.size != length) return BikeControl.Reply(Result.InvalidParameter)
        if (op == Op.SetTargetInclination && applyGrade == null) return BikeControl.Reply(Result.OpCodeNotSupported)
        if (approved.value?.client != client) return BikeControl.Reply(Result.ControlNotPermitted)
        if (op == Op.RequestControl) return BikeControl.Reply(Result.Success)
        val status = when (op) {
            Op.SetTargetInclination -> {
                val tenths = (bytes[1].toInt() and 255) or (bytes[2].toInt() shl 8)
                if (!valid(tenths)) return BikeControl.Reply(Result.InvalidParameter)
                if (paused || applyGrade?.invoke(tenths) != true) return BikeControl.Reply(Result.OperationFailed)
                byteArrayOf(Status.TargetInclineChanged.toByte(), bytes[1], bytes[2])
            }
            Op.Reset -> {
                endWorkout()
                byteArrayOf(Status.Reset.toByte())
            }
            Op.StopOrPause -> {
                if (bytes[1].toInt() !in 1..2) return BikeControl.Reply(Result.InvalidParameter)
                if (bytes[1].toInt() == 1) endWorkout() else paused = true
                byteArrayOf(Status.StoppedOrPausedByUser.toByte(), bytes[1])
            }
            else -> {
                paused = false
                byteArrayOf(Status.StartedOrResumedByUser.toByte())
            }
        }
        return BikeControl.Reply(Result.Success, status)
    }
}
