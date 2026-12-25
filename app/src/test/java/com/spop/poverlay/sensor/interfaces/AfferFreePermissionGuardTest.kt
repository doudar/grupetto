package com.spop.poverlay.sensor.interfaces

import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.util.Log
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.afferfree.Machine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AfferFreePermissionGuardTest {

    @Test
    fun `resolveInstalledAfferFree marks permissionGranted true when BIKE permission is granted`() {
        val equipmentIntent = mockk<Intent>(relaxed = true)
        val usbIntent = mockk<Intent>(relaxed = true)
        val checkedPermissions = mutableListOf<String>()

        val endpoint = resolveInstalledAfferFree(
            candidates = listOf(equipmentIntent, usbIntent),
            resolveService = { intent ->
                if (intent === equipmentIntent) {
                    ResolvedAfferFreeService(
                        exported = true,
                        managesAffernet = true,
                        permission = AFFERFREE_BIKE_PERMISSION,
                    )
                } else null
            },
            isPermissionGranted = { permission ->
                checkedPermissions += permission
                true
            },
        )

        assertNotNull(endpoint)
        assertSame(equipmentIntent, endpoint!!.intent)
        assertTrue(endpoint.managesAffernet)
        assertTrue(endpoint.permissionGranted)
        assertEquals(listOf(AFFERFREE_BIKE_PERMISSION), checkedPermissions)
    }

    @Test
    fun `resolveInstalledAfferFree reports Tread+ support separately from the permission grant`() {
        for (supported in listOf(true, false)) for (granted in listOf(true, false)) {
            val endpoint = resolveInstalledAfferFree(
                candidates = listOf(mockk<Intent>(relaxed = true)),
                resolveService = {
                    ResolvedAfferFreeService(exported = true, managesAffernet = false,
                        permission = AFFERFREE_BIKE_PERMISSION, auroraTelemetry = supported)
                },
                isPermissionGranted = { granted },
            )

            assertEquals(supported, endpoint!!.auroraTelemetry)
            assertEquals(granted, endpoint.permissionGranted)
        }
    }

    @Test
    fun `resolveInstalledAfferFree flags permissionGranted false for install-order trap`() {
        val equipmentIntent = mockk<Intent>(relaxed = true)
        val checkedPermissions = mutableListOf<String>()

        val endpoint = resolveInstalledAfferFree(
            candidates = listOf(equipmentIntent),
            resolveService = {
                ResolvedAfferFreeService(
                    exported = true,
                    managesAffernet = false,
                    permission = AFFERFREE_BIKE_PERMISSION,
                )
            },
            isPermissionGranted = { permission ->
                checkedPermissions += permission
                false
            },
        )

        assertNotNull(endpoint)
        assertSame(equipmentIntent, endpoint!!.intent)
        assertFalse(endpoint.permissionGranted)
        assertEquals(listOf(AFFERFREE_BIKE_PERMISSION), checkedPermissions)
    }

    @Test
    fun `resolveInstalledAfferFree respects custom service permission when declared`() {
        val equipmentIntent = mockk<Intent>(relaxed = true)
        val customPermission = "org.afferfree.permission.CUSTOM"
        val checkedPermissions = mutableListOf<String>()

        val endpoint = resolveInstalledAfferFree(
            candidates = listOf(equipmentIntent),
            resolveService = {
                ResolvedAfferFreeService(
                    exported = true,
                    managesAffernet = false,
                    permission = customPermission,
                )
            },
            isPermissionGranted = { permission ->
                checkedPermissions += permission
                permission == customPermission
            },
        )

        assertNotNull(endpoint)
        assertTrue(endpoint!!.permissionGranted)
        assertEquals(listOf(customPermission), checkedPermissions)
    }

    @Test
    fun `resolveInstalledAfferFree allows standalone service that declares no permission`() {
        val equipmentIntent = mockk<Intent>(relaxed = true)
        for (rawPermission in listOf(null, "", "   ")) {
            val checkedPermissions = mutableListOf<String>()
            val endpoint = resolveInstalledAfferFree(
                candidates = listOf(equipmentIntent),
                resolveService = {
                    ResolvedAfferFreeService(
                        exported = true,
                        managesAffernet = false,
                        permission = rawPermission,
                    )
                },
                isPermissionGranted = { permission ->
                    checkedPermissions += permission
                    false
                },
            )
            assertNotNull(endpoint)
            assertTrue(endpoint!!.permissionGranted)
            assertTrue(checkedPermissions.isEmpty())
        }
    }

    @Test
    fun `resolveInstalledAfferFree skips unexported services and falls through to second candidate`() {
        val equipmentIntent = mockk<Intent>(relaxed = true)
        val usbIntent = mockk<Intent>(relaxed = true)

        val endpoint = resolveInstalledAfferFree(
            candidates = listOf(equipmentIntent, usbIntent),
            resolveService = { intent ->
                when {
                    intent === equipmentIntent -> ResolvedAfferFreeService(
                        exported = false,
                        managesAffernet = true,
                        permission = AFFERFREE_BIKE_PERMISSION,
                    )
                    intent === usbIntent -> ResolvedAfferFreeService(
                        exported = true,
                        managesAffernet = false,
                        permission = AFFERFREE_BIKE_PERMISSION,
                    )
                    else -> null
                }
            },
            isPermissionGranted = { true },
        )

        assertNotNull(endpoint)
        assertSame(usbIntent, endpoint!!.intent)
        assertFalse(endpoint.managesAffernet)
        assertTrue(endpoint.permissionGranted)
    }

    @Test
    fun `resolveInstalledAfferFree returns null when no exported standalone service resolves`() {
        val equipmentIntent = mockk<Intent>(relaxed = true)
        val usbIntent = mockk<Intent>(relaxed = true)

        val endpoint = resolveInstalledAfferFree(
            candidates = listOf(equipmentIntent, usbIntent),
            resolveService = { null },
            isPermissionGranted = { true },
        )

        assertNull(endpoint)
    }

    @Test
    fun `EquipmentSensorInterface blocks built-in USB fallback when standalone permission is denied`() = runBlocking {
        mockkStatic(Log::class)
        every { Log.i(any(), any()) } returns 0
        try {
            val context = mockk<Context>(relaxed = true)
            val standaloneIntent = mockk<Intent>(relaxed = true)
            every { context.applicationContext } returns context
            every { context.bindService(any(), any<ServiceConnection>(), any<Int>()) } returns false

            val owner = SupervisorJob()
            val sensor = EquipmentSensorInterface(
                context = context,
                scope = CoroutineScope(owner),
                machine = Machine.PLUS,
                controlSupported = false,
                native = null,
                installed = { AfferFreeEndpoint(standaloneIntent, managesAffernet = false, permissionGranted = false) },
                internalBike = { false },
                metricsAvailable = { false },
            )

            val job = launch { sensor.power.collect() }
            try {
                val status = withTimeout(5_000) { sensor.status.first { it.standalonePermissionDenied } }
                assertTrue(status.terminalError)
                assertFalse(status.connected)
                assertEquals(EquipmentProvider.Installed, status.provider)
                assertEquals(STANDALONE_AFFERFREE_PERMISSION_MESSAGE, status.message)
            } finally {
                job.cancelAndJoin()
                owner.cancelAndJoin()
            }

            verify(exactly = 0) { context.bindService(any(), any<ServiceConnection>(), any<Int>()) }
            verify(exactly = 0) { context.stopService(any()) }
        } finally {
            unmockkStatic(Log::class)
        }
    }

    @Test
    fun `EquipmentSensorInterface skips passive Affernet and built-in SensorData when standalone permission is denied on Bike`() = runBlocking {
        mockkStatic(Log::class)
        every { Log.i(any(), any()) } returns 0
        try {
            val context = mockk<Context>(relaxed = true)
            val standaloneIntent = mockk<Intent>(relaxed = true)
            every { context.applicationContext } returns context
            every { context.bindService(any(), any<ServiceConnection>(), any<Int>()) } returns false

            val owner = SupervisorJob()
            val sensor = EquipmentSensorInterface(
                context = context,
                scope = CoroutineScope(owner),
                machine = Machine.BIKE,
                controlSupported = false,
                native = null,
                installed = { AfferFreeEndpoint(standaloneIntent, managesAffernet = true, permissionGranted = false) },
                internalBike = { true },
                metricsAvailable = { false },
            )

            val job = launch { sensor.power.collect() }
            try {
                val status = withTimeout(5_000) { sensor.status.first { it.standalonePermissionDenied } }
                assertTrue(status.terminalError)
                assertFalse(status.connected)
                assertEquals(EquipmentProvider.Installed, status.provider)
                assertEquals(STANDALONE_AFFERFREE_PERMISSION_MESSAGE, status.message)
            } finally {
                job.cancelAndJoin()
                owner.cancelAndJoin()
            }

            verify(exactly = 0) { context.bindService(any(), any<ServiceConnection>(), any<Int>()) }
            verify(exactly = 0) { context.stopService(any()) }
        } finally {
            unmockkStatic(Log::class)
        }
    }
}
