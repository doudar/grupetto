package com.spop.poverlay.dircon

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import timber.log.Timber

class DirConMdnsAdvertiser(
    context: Context,
    private val serviceNameProvider: () -> String = { DirConConstants.MdnsServiceName },
) {
    private companion object {
        const val UnregisterFallbackDelayMs = 1_000L
        const val RetryDelayMs = 1_500L
        const val MaxRegistrationRetries = 2
    }

    private data class RegistrationRequest(
        val generation: Long,
        val port: Int,
        val serviceUuids: List<String>,
        val serialNumber: String,
        val instanceName: String,
        val attempt: Int = 0,
    )

    private val nsdManager = try {
        context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    } catch (error: RuntimeException) {
        Timber.w(error, "DIRCON Android service discovery unavailable")
        null
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var generation = 0L
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var unregisteringListener: NsdManager.RegistrationListener? = null
    private var activeRequest: RegistrationRequest? = null
    private var pendingRequest: RegistrationRequest? = null
    private var fallbackJob: Job? = null

    fun start(port: Int, serviceUuids: List<String>, serialNumber: String) {
        val manager = nsdManager ?: run {
            Timber.w("DIRCON mDNS unavailable, connect directly to TCP port $port")
            return
        }
        val instanceName = serviceNameProvider().trim().ifEmpty { DirConConstants.MdnsServiceName }
        val request: RegistrationRequest
        val previousListener: NsdManager.RegistrationListener?
        val deferForUnregister: Boolean
        synchronized(lock) {
            val current = activeRequest
            if (registrationListener != null &&
                unregisteringListener == null &&
                pendingRequest == null &&
                current != null &&
                current.port == port &&
                current.instanceName == instanceName &&
                current.serialNumber == serialNumber &&
                current.serviceUuids == serviceUuids
            ) {
                return
            }
            val token = ++generation
            request = RegistrationRequest(token, port, serviceUuids, serialNumber, instanceName)
            fallbackJob?.cancel()
            fallbackJob = null
            previousListener = registrationListener
            if (previousListener != null) {
                // Wait for NsdManager's async unregister callback before registering the replacement
                // name so older Android stacks don't collide and suffix the name with "(2)".
                pendingRequest = request
                registrationListener = null
                unregisteringListener = previousListener
                activeRequest = null
                deferForUnregister = true
                fallbackJob = scope.launch {
                    delay(UnregisterFallbackDelayMs)
                    flushPendingRegistration(token)
                }
            } else if (unregisteringListener != null) {
                // An earlier rename is still unregistering; keep waiting so A -> B -> A does not
                // register A while the previous A registration is still being removed.
                pendingRequest = request
                deferForUnregister = true
                fallbackJob = scope.launch {
                    delay(UnregisterFallbackDelayMs)
                    flushPendingRegistration(token)
                }
            } else {
                pendingRequest = null
                deferForUnregister = false
            }
        }
        if (previousListener != null) {
            val unregistered = runCatching { manager.unregisterService(previousListener) }
                .onFailure { Timber.d(it, "DIRCON mDNS unregister skipped") }
                .isSuccess
            if (!unregistered) {
                synchronized(lock) {
                    if (unregisteringListener === previousListener) unregisteringListener = null
                }
                flushPendingRegistration(request.generation)
            }
        } else if (!deferForUnregister) {
            registerNow(request)
        }
    }

    fun stop() {
        val listener = synchronized(lock) {
            generation++
            fallbackJob?.cancel()
            fallbackJob = null
            pendingRequest = null
            activeRequest = null
            registrationListener.also {
                registrationListener = null
                if (it != null) unregisteringListener = it
            }
        }
        listener?.let {
            val unregistered = runCatching { nsdManager?.unregisterService(it) }
                .onFailure { Timber.d(it, "DIRCON mDNS unregister skipped") }
                .isSuccess
            if (!unregistered) {
                synchronized(lock) {
                    if (unregisteringListener === it) unregisteringListener = null
                }
            }
        }
    }

    private fun flushPendingRegistration(expectedGeneration: Long) {
        val toRegister = synchronized(lock) {
            val pending = pendingRequest ?: return
            if (pending.generation != expectedGeneration) return
            pendingRequest = null
            unregisteringListener = null
            fallbackJob?.cancel()
            fallbackJob = null
            pending
        }
        registerNow(toRegister)
    }

    private fun registerNow(request: RegistrationRequest) {
        val manager = nsdManager ?: return
        val identity = request.serialNumber.toMdnsIdentity()
        val bleServiceUuidList = request.serviceUuids.joinToString(",") { it.toDirConTxtUuid() }
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = request.instanceName
            serviceType = DirConConstants.MdnsServiceType
            this.port = request.port
            setAttribute("ble-service-uuids", bleServiceUuidList)
            setAttribute("serial-number", identity.serialNumber)
            setAttribute("mac-address", identity.macAddress)
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(registeredServiceInfo: NsdServiceInfo) {
                val isCurrent = synchronized(lock) { registrationListener === this }
                if (!isCurrent) {
                    Timber.d("Unregistering stale DIRCON mDNS service %s", registeredServiceInfo.serviceName)
                    runCatching { manager.unregisterService(this) }
                        .onFailure { Timber.d(it, "Stale DIRCON mDNS unregister skipped") }
                    return
                }
                val registeredName = registeredServiceInfo.serviceName
                if (registeredName != request.instanceName) {
                    Timber.w(
                        "DIRCON mDNS registered name changed by OS: requested=%s registered=%s",
                        request.instanceName,
                        registeredName,
                    )
                }
                Timber.i(
                    "DIRCON mDNS registered as $registeredName." +
                        "${registeredServiceInfo.serviceType} mac=${identity.macAddress} " +
                        "serial=${identity.serialNumber} services=$bleServiceUuidList"
                )
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Timber.w("DIRCON mDNS registration failed: $errorCode (attempt ${request.attempt + 1})")
                synchronized(lock) {
                    if (registrationListener === this) {
                        registrationListener = null
                        activeRequest = null
                    }
                    if (generation == request.generation && request.attempt < MaxRegistrationRetries) {
                        val retry = request.copy(attempt = request.attempt + 1)
                        fallbackJob?.cancel()
                        fallbackJob = scope.launch {
                            delay(RetryDelayMs)
                            val stillCurrent = synchronized(lock) { generation == retry.generation }
                            if (stillCurrent) registerNow(retry)
                        }
                    }
                }
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                Timber.i("DIRCON mDNS unregistered")
                val pending = synchronized(lock) {
                    if (unregisteringListener !== this) return@synchronized null
                    unregisteringListener = null
                    pendingRequest?.takeIf { it.generation == generation }?.also {
                        pendingRequest = null
                        fallbackJob?.cancel()
                        fallbackJob = null
                    }
                }
                if (pending != null) {
                    registerNow(pending)
                }
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Timber.w("DIRCON mDNS unregistration failed: $errorCode")
                val pending = synchronized(lock) {
                    if (unregisteringListener !== this) return@synchronized null
                    unregisteringListener = null
                    pendingRequest?.takeIf { it.generation == generation }?.also {
                        pendingRequest = null
                        fallbackJob?.cancel()
                        fallbackJob = null
                    }
                }
                if (pending != null) {
                    registerNow(pending)
                }
            }
        }

        val accepted = synchronized(lock) {
            if (generation != request.generation) {
                false
            } else {
                registrationListener = listener
                activeRequest = request
                true
            }
        }
        if (!accepted) return

        runCatching {
            manager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure { error ->
            Timber.w(error, "DIRCON mDNS registerService threw")
            synchronized(lock) {
                if (registrationListener === listener) {
                    registrationListener = null
                    activeRequest = null
                }
            }
            return
        }
        Timber.i(
            "DIRCON mDNS registering as ${request.instanceName}.${DirConConstants.MdnsServiceType} " +
                "mac=${identity.macAddress} serial=${identity.serialNumber} services=$bleServiceUuidList"
        )
    }
}

private data class MdnsIdentity(val macAddress: String, val serialNumber: String)

private fun String.toMdnsIdentity(): MdnsIdentity {
    val macBytes = hashCode().let { hash ->
        byteArrayOf(
            0x02, // Locally administered, unicast address.
            0x47, // "G" for Grupetto.
            ((hash ushr 24) and 0xFF).toByte(),
            ((hash ushr 16) and 0xFF).toByte(),
            ((hash ushr 8) and 0xFF).toByte(),
            (hash and 0xFF).toByte()
        )
    }
    val octets = macBytes.map { "%02X".format(it.toInt() and 0xFF) }
    val macAddress = octets.joinToString("-")
    return MdnsIdentity(
        macAddress = macAddress,
        serialNumber = macAddress.toSmartSpinStyleSerialNumber()
    )
}

private fun String.toSmartSpinStyleSerialNumber(): String {
    val sourceIndexes = intArrayOf(0, 1, 3, 4, 6, 7)
    return sourceIndexes.joinToString("") { index ->
        "%02X".format(this[index].code)
    }
}

private fun String.toDirConTxtUuid(): String {
    val normalized = removePrefix("0x").removePrefix("0X").lowercase()
    return if (normalized.length == 4) {
        "0x$normalized"
    } else {
        normalized
    }
}
