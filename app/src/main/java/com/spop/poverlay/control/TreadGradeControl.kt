package com.spop.poverlay.control

import com.spop.poverlay.ble.FitnessMachineConstants.FitnessMachineControlPointProcedure as Op
import com.spop.poverlay.ble.FitnessMachineConstants.FitnessMachineControlPointResultCode as Result
import com.spop.poverlay.ble.FitnessMachineConstants.FitnessMachineStatus as Status

/** Absolute incline in tenths of a percent. Each request is applied once. */
class TreadGradeControl(
    val maxTenths: Int,
    val stepTenths: Int,
    private val applyGrade: (Int) -> Boolean
) {
    init {
        require(maxTenths in 1..Short.MAX_VALUE && stepTenths in 1..maxTenths && maxTenths % stepTenths == 0)
    }

    private var owner: String? = null
    private var paused = false

    val rangeBytes: ByteArray get() = byteArrayOf(0, 0, maxTenths.toByte(), (maxTenths shr 8).toByte(),
        stepTenths.toByte(), (stepTenths shr 8).toByte())

    @Synchronized fun localGrade(tenths: Int): Boolean = valid(tenths) && applyGrade(tenths)

    private fun valid(tenths: Int) = tenths in 0..maxTenths && tenths % stepTenths == 0

    @Synchronized fun disconnect(client: String) {
        if (client == owner) {
            owner = null
            paused = false
        }
    }

    @Synchronized fun disconnectTransport(prefix: String) {
        owner?.takeIf { it.startsWith(prefix) }?.let(::disconnect)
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
        if (op == Op.RequestControl) {
            if (owner != null && owner != client) return BikeControl.Reply(Result.ControlNotPermitted)
            owner = client
            return BikeControl.Reply(Result.Success)
        }
        if (owner != client) return BikeControl.Reply(Result.ControlNotPermitted)
        val status = when (op) {
            Op.SetTargetInclination -> {
                val tenths = (bytes[1].toInt() and 255) or (bytes[2].toInt() shl 8)
                if (!valid(tenths)) return BikeControl.Reply(Result.InvalidParameter)
                if (paused || !applyGrade(tenths)) return BikeControl.Reply(Result.OperationFailed)
                byteArrayOf(Status.TargetInclineChanged.toByte(), bytes[1], bytes[2])
            }
            Op.Reset -> {
                paused = false
                byteArrayOf(Status.Reset.toByte())
            }
            Op.StopOrPause -> {
                if (bytes[1].toInt() !in 1..2) return BikeControl.Reply(Result.InvalidParameter)
                paused = true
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
