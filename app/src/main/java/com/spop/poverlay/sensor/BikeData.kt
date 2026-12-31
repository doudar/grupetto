package com.spop.poverlay.sensor

import android.os.Parcel
import android.os.Parcelable

/**
 * Parcelable representation matching the sequential Binder wire format
 * transmitted by Peloton's Affernet service (`IV1Callback` / `IBikeInterface`).
 *
 * Not affiliated with or endorsed by Peloton; field order and fixed wire lengths
 * (such as the 15-element [errorMap] array) are preserved strictly for binary
 * Binder wire compatibility so callers can continue reading trailing fields from
 * the same [Parcel].
 */
class BikeData(
    val rpm: Long = 0L,
    val power: Long = 0L,
    val stepperMotorPosition: Long = 0L,
    val loadCellReading: Long = 0L,
    val currentResistance: Int = 0,
    val targetResistance: Int = 0,
    val fwVersionNumber: String? = null,
    val packetData: ByteArray? = null,
    val packetTime: String? = null,
    val stepperMotorStartPosition: Int = 0,
    val stepperMotorEndPosition: Int = 0,
    val calibrationState: Int = 0,
    val encoderAngle: Int = 0,
    val systemState: Int = 0,
    val errorIndex: Int = 0,
    val error1Code: Int = 0,
    val error1Time: String? = null,
    val error2Code: Int = 0,
    val error2Time: String? = null,
    val error3Code: Int = 0,
    val error3Time: String? = null,
    val error4Code: Int = 0,
    val error4Time: String? = null,
    val error5Code: Int = 0,
    val error5Time: String? = null,
    val errorMap: IntArray = IntArray(ERROR_MAP_LENGTH),
    val loadCellTable: String? = null,
    val loadCellTableCrc: Int = 0,
    val pSerial: String? = null,
    val qSerial: String? = null,
    val bikeFrameSerial: String? = null,
    val loadCellSerial: String? = null,
    val loadCellOffset: Float = 0f,
    val dataWriteCycle: Int = 0,
    val dataWriteDate: String? = null,
    val dataWriteTime: String? = null,
    val loadCellZeroData: Int = 0,
    val loadCellCalSpan: Int = 0,
    val loadCellTempCount: Int = 0,
    val resistanceOffset: Float = 0f,
    val positionOffset: Int = 0,
    val loadCellTableStatus: Int = 0,
    val v1Resistance: Float = 0f,
    val loadCellVersion: String? = null,
    val appliedPositionOffset: Int = 0,
    val stallThreshold: Int = 0,
    val hardwareVersion: String? = null,
    val adValue: Int = 0,
    val powerZoneAutoFollowEnabled: Int = 0,
    val powerZoneAutoFollowPowerSetPoint: Int = 0,
    val powerZoneAutoFollowTargetResistance: Float = 0f,
    val powerZoneAutoFollowStatus: Int = 0,
    val pzafRampUpRate: Int = 0,
    val pzafRampDownRate: Int = 0,
    val pzafMaxResistanceSetPoint: Int = 0,
    val pzafMinUpdateRPM: Int = 0,
) : Parcelable {

    init {
        require(errorMap.size == ERROR_MAP_LENGTH) {
            "BikeData.errorMap must contain exactly $ERROR_MAP_LENGTH elements, was ${errorMap.size}"
        }
    }

    override fun describeContents(): Int = 0

    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeLong(rpm)
        dest.writeLong(power)
        dest.writeLong(stepperMotorPosition)
        dest.writeLong(loadCellReading)
        dest.writeInt(currentResistance)
        dest.writeInt(targetResistance)
        dest.writeString(fwVersionNumber)
        dest.writeByteArray(packetData)
        dest.writeString(packetTime)
        dest.writeInt(stepperMotorStartPosition)
        dest.writeInt(stepperMotorEndPosition)
        dest.writeInt(calibrationState)
        dest.writeInt(encoderAngle)
        dest.writeInt(systemState)
        dest.writeInt(errorIndex)
        dest.writeInt(error1Code)
        dest.writeString(error1Time)
        dest.writeInt(error2Code)
        dest.writeString(error2Time)
        dest.writeInt(error3Code)
        dest.writeString(error3Time)
        dest.writeInt(error4Code)
        dest.writeString(error4Time)
        dest.writeInt(error5Code)
        dest.writeString(error5Time)
        dest.writeIntArray(errorMap)
        dest.writeString(loadCellTable)
        dest.writeInt(loadCellTableCrc)
        dest.writeString(pSerial)
        dest.writeString(qSerial)
        dest.writeString(bikeFrameSerial)
        dest.writeString(loadCellSerial)
        dest.writeFloat(loadCellOffset)
        dest.writeInt(dataWriteCycle)
        dest.writeString(dataWriteDate)
        dest.writeString(dataWriteTime)
        dest.writeInt(loadCellZeroData)
        dest.writeInt(loadCellCalSpan)
        dest.writeInt(loadCellTempCount)
        dest.writeFloat(resistanceOffset)
        dest.writeInt(positionOffset)
        dest.writeInt(loadCellTableStatus)
        dest.writeFloat(v1Resistance)
        dest.writeString(loadCellVersion)
        dest.writeInt(appliedPositionOffset)
        dest.writeInt(stallThreshold)
        dest.writeString(hardwareVersion)
        dest.writeInt(adValue)
        dest.writeInt(powerZoneAutoFollowEnabled)
        dest.writeInt(powerZoneAutoFollowPowerSetPoint)
        dest.writeFloat(powerZoneAutoFollowTargetResistance)
        dest.writeInt(powerZoneAutoFollowStatus)
        dest.writeInt(pzafRampUpRate)
        dest.writeInt(pzafRampDownRate)
        dest.writeInt(pzafMaxResistanceSetPoint)
        dest.writeInt(pzafMinUpdateRPM)
    }

    companion object {
        private const val ERROR_MAP_LENGTH = 15

        @JvmField
        val CREATOR: Parcelable.Creator<BikeData> = object : Parcelable.Creator<BikeData> {
            override fun createFromParcel(parcel: Parcel): BikeData {
                val rpm = parcel.readLong()
                val power = parcel.readLong()
                val stepperMotorPosition = parcel.readLong()
                val loadCellReading = parcel.readLong()
                val currentResistance = parcel.readInt()
                val targetResistance = parcel.readInt()
                val fwVersionNumber = parcel.readString()
                val packetData = parcel.createByteArray()
                val packetTime = parcel.readString()
                val stepperMotorStartPosition = parcel.readInt()
                val stepperMotorEndPosition = parcel.readInt()
                val calibrationState = parcel.readInt()
                val encoderAngle = parcel.readInt()
                val systemState = parcel.readInt()
                val errorIndex = parcel.readInt()
                val error1Code = parcel.readInt()
                val error1Time = parcel.readString()
                val error2Code = parcel.readInt()
                val error2Time = parcel.readString()
                val error3Code = parcel.readInt()
                val error3Time = parcel.readString()
                val error4Code = parcel.readInt()
                val error4Time = parcel.readString()
                val error5Code = parcel.readInt()
                val error5Time = parcel.readString()
                val errorMap = IntArray(ERROR_MAP_LENGTH).also { parcel.readIntArray(it) }
                val loadCellTable = parcel.readString()
                val loadCellTableCrc = parcel.readInt()
                val pSerial = parcel.readString()
                val qSerial = parcel.readString()
                val bikeFrameSerial = parcel.readString()
                val loadCellSerial = parcel.readString()
                val loadCellOffset = parcel.readFloat()
                val dataWriteCycle = parcel.readInt()
                val dataWriteDate = parcel.readString()
                val dataWriteTime = parcel.readString()
                val loadCellZeroData = parcel.readInt()
                val loadCellCalSpan = parcel.readInt()
                val loadCellTempCount = parcel.readInt()
                val resistanceOffset = parcel.readFloat()
                val positionOffset = parcel.readInt()
                val loadCellTableStatus = parcel.readInt()
                val v1Resistance = parcel.readFloat()
                val loadCellVersion = parcel.readString()
                val appliedPositionOffset = parcel.readInt()
                val stallThreshold = parcel.readInt()
                val hardwareVersion = parcel.readString()
                val adValue = parcel.readInt()
                val powerZoneAutoFollowEnabled = parcel.readInt()
                val powerZoneAutoFollowPowerSetPoint = parcel.readInt()
                val powerZoneAutoFollowTargetResistance = parcel.readFloat()
                val powerZoneAutoFollowStatus = parcel.readInt()
                val pzafRampUpRate = parcel.readInt()
                val pzafRampDownRate = parcel.readInt()
                val pzafMaxResistanceSetPoint = parcel.readInt()
                val pzafMinUpdateRPM = parcel.readInt()

                return BikeData(
                    rpm = rpm,
                    power = power,
                    stepperMotorPosition = stepperMotorPosition,
                    loadCellReading = loadCellReading,
                    currentResistance = currentResistance,
                    targetResistance = targetResistance,
                    fwVersionNumber = fwVersionNumber,
                    packetData = packetData,
                    packetTime = packetTime,
                    stepperMotorStartPosition = stepperMotorStartPosition,
                    stepperMotorEndPosition = stepperMotorEndPosition,
                    calibrationState = calibrationState,
                    encoderAngle = encoderAngle,
                    systemState = systemState,
                    errorIndex = errorIndex,
                    error1Code = error1Code,
                    error1Time = error1Time,
                    error2Code = error2Code,
                    error2Time = error2Time,
                    error3Code = error3Code,
                    error3Time = error3Time,
                    error4Code = error4Code,
                    error4Time = error4Time,
                    error5Code = error5Code,
                    error5Time = error5Time,
                    errorMap = errorMap,
                    loadCellTable = loadCellTable,
                    loadCellTableCrc = loadCellTableCrc,
                    pSerial = pSerial,
                    qSerial = qSerial,
                    bikeFrameSerial = bikeFrameSerial,
                    loadCellSerial = loadCellSerial,
                    loadCellOffset = loadCellOffset,
                    dataWriteCycle = dataWriteCycle,
                    dataWriteDate = dataWriteDate,
                    dataWriteTime = dataWriteTime,
                    loadCellZeroData = loadCellZeroData,
                    loadCellCalSpan = loadCellCalSpan,
                    loadCellTempCount = loadCellTempCount,
                    resistanceOffset = resistanceOffset,
                    positionOffset = positionOffset,
                    loadCellTableStatus = loadCellTableStatus,
                    v1Resistance = v1Resistance,
                    loadCellVersion = loadCellVersion,
                    appliedPositionOffset = appliedPositionOffset,
                    stallThreshold = stallThreshold,
                    hardwareVersion = hardwareVersion,
                    adValue = adValue,
                    powerZoneAutoFollowEnabled = powerZoneAutoFollowEnabled,
                    powerZoneAutoFollowPowerSetPoint = powerZoneAutoFollowPowerSetPoint,
                    powerZoneAutoFollowTargetResistance = powerZoneAutoFollowTargetResistance,
                    powerZoneAutoFollowStatus = powerZoneAutoFollowStatus,
                    pzafRampUpRate = pzafRampUpRate,
                    pzafRampDownRate = pzafRampDownRate,
                    pzafMaxResistanceSetPoint = pzafMaxResistanceSetPoint,
                    pzafMinUpdateRPM = pzafMinUpdateRPM,
                )
            }

            override fun newArray(size: Int): Array<BikeData?> = arrayOfNulls(size)
        }
    }
}
