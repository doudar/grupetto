package com.spop.poverlay.sensor.discovery

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Parcel
import androidx.test.platform.app.InstrumentationRegistry
import com.spop.poverlay.sensor.interfaces.EquipmentStatus
import com.spop.poverlay.sensor.interfaces.SensorInterface
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PermanentDiscoveryTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun endpoint(action: String) = BikeServiceEndpoint("com.spop.poverlay.test",
        "com.spop.poverlay.sensor.discovery.InterfaceProbeFixtureService", action)
    private fun isolatedContext(): Context = object : ContextWrapper(context) {
        private val id = "discovery-test-${java.util.UUID.randomUUID()}"
        override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("$id-$name", mode)
        override fun getExternalFilesDir(type: String?) = File(cacheDir, id).apply { mkdirs() }
    }

    @Test fun passiveReportWorksDuringFallbackWithoutStartingProbesOrWritingScanFiles() = runBlocking {
        val isolated = isolatedContext()
        var reads = 0
        val discovery = BikeServiceDiscovery(isolated, {
            reads++
            BikeServiceInventory(emptyList(), listOf("snapshot $reads"))
        }) { error("No service bindings expected") }
        discovery.pauseScans(true)
        val before = discovery.state.value
        discovery.scan()
        assertEquals("snapshot 1", discovery.passiveInventory().notes.single())
        assertEquals("snapshot 2", discovery.passiveInventory().notes.single())
        assertSame(before, discovery.state.value)
        assertTrue(discovery.scansPaused)
        assertFalse(BikeDiscoveryStore(isolated).reportFile.exists())
    }

    @Test fun cancellingScanForSensorDataDoesNotWaitForReport() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val releaseReport = CompletableDeferred<Unit>()
        val discovery = BikeServiceDiscovery(isolatedContext(), {
            if (started.complete(Unit)) awaitCancellation()
            releaseReport.await()
            BikeServiceInventory(emptyList(), listOf("independent"))
        })
        discovery.scan()
        withTimeout(5_000) { started.await() }
        val report = async(start = CoroutineStart.UNDISPATCHED) { discovery.passiveInventory() }
        withTimeout(5_000) { discovery.pauseScans(true) }
        assertFalse(discovery.state.value.scanning)
        assertFalse(report.isCompleted)
        releaseReport.complete(Unit)
        assertEquals("independent", withTimeout(5_000) { report.await() }.notes.single())
    }

    @Test fun dedicatedUsbControllerIgnoresSavedBikeProfileAndSkipsScansWithoutErasingIt() {
        val isolated = isolatedContext()
        val original = BikeServiceProfile(endpoint("vendor.cycle.V1"), BikeProtocol.AffernetV1)
        val store = BikeDiscoveryStore(isolated)
        assertTrue(store.select(original))
        for (usb in listOf(0xa004, 0xa006, 0xa008, 0xa00b, 0xa00d, 0xc008)) {
            val discovery = BikeServiceDiscovery(isolated,
                inventoryProvider = { error("No bike scan expected") },
                controller = org.afferfree.Machine.usb(0x317e, usb))
            assertNull(discovery.selectedProfile())
            assertNull(discovery.state.value.saved)
            discovery.scan()
            assertFalse(discovery.state.value.scanning)
            assertEquals(original, store.selected())
        }
    }

    @Test fun directUsbSuspendsDiscoveryAndPreservesTheSavedProviderAcrossRestarts() {
        val isolated = isolatedContext()
        val original = BikeServiceProfile(endpoint("vendor.cycle.V1"), BikeProtocol.AffernetV1)
        val store = BikeDiscoveryStore(isolated)
        assertFalse(store.useAfferFree)
        assertTrue(store.select(original))
        assertTrue(BikeServiceDiscovery(isolated).setAfferFree(true))
        val direct = BikeServiceDiscovery(isolated, inventoryProvider = { error("Unexpected scan") })
        assertTrue(direct.useAfferFree)
        assertNull(direct.selectedProfile())
        direct.scan()
        assertFalse(direct.state.value.scanning)
        assertEquals(original, direct.state.value.saved)
        assertTrue(direct.setAfferFree(false))
        val restored = BikeServiceDiscovery(isolated)
        assertFalse(restored.useAfferFree)
        assertEquals(original, restored.state.value.selected)
    }

    @Test fun automaticSelectionClearsBothTheAfferFreePreferenceAndSavedService() {
        val isolated = isolatedContext()
        val store = BikeDiscoveryStore(isolated)
        assertTrue(store.select(BikeServiceProfile(endpoint("vendor.cycle.V1"), BikeProtocol.AffernetV1)))
        assertTrue(store.setAfferFree(true))
        assertTrue(BikeServiceDiscovery(isolated).useAutomatic())
        val restored = BikeServiceDiscovery(isolated)
        assertFalse(restored.useAfferFree)
        assertNull(restored.selectedProfile())
        assertNull(restored.state.value.saved)
    }

    @Test fun manifestInventoryFindsUnknownActionsWithoutAQueryAllowlist() = runBlocking {
        val inventory = collectBikeServiceInventory(context)
        val service = inventory.services.single { it.className == endpoint("").className }
        assertTrue(service.accessible)
        assertTrue(service.actions.any { it.name == "vendor.cycle.V1" })
        assertTrue(service.actions.any { it.name == "vendor.cycle.UNKNOWN" })
    }

    @Test fun renamedV1AndBikePlusContractsProvideRealBinderTelemetry() = runBlocking {
        for ((action, protocol) in listOf("vendor.cycle.V1" to BikeProtocol.AffernetV1, "vendor.cycle.PLUS" to BikeProtocol.AffernetBikePlus)) {
            val result = withTimeout(8_000) { probeBikeEndpoint(context, endpoint(action)) }
            assertEquals(result.toString(), protocol, result.protocol)
            assertEquals(BikeTelemetrySample(1234.5f, 0f, 31f), result.sample)
            assertNotNull(result.profile)
        }
    }

    @Test fun sensorDataUsesOnlyBikeModeEvenIfASavedEndpointContainsFakeDataCategory() = runBlocking {
        val endpoint = BikeServiceEndpoint("com.spop.poverlay.test",
            "com.spop.poverlay.sensor.discovery.DiscoveryFixtureService", BikeProtocol.SensorData.action,
            listOf("com.peloton.sensor.category.FAKE_DATA", SENSOR_DATA_BIKE_CATEGORY, "com.peloton.sensor.category.AURORA"))
        assertEquals(setOf(SENSOR_DATA_BIKE_CATEGORY), endpoint.intent().categories)
        val result = probeBikeEndpoint(context, endpoint)
        assertEquals(result.toString(), BikeProtocol.SensorData, result.protocol)
        assertEquals(BikeTelemetrySample(250.5f, 0f, 31f), result.sample)
    }

    @Test fun unknownBinderAndUnrelatedMessengerReceiveNoGuessedTelemetryTransactions() = runBlocking {
        // Keep the fixture alive across the checks so its counter survives all unbindings.
        withBikeBinding(context, endpoint("vendor.cycle.UNKNOWN")) { binder ->
            fun count(): Int {
                val data = Parcel.obtain(); val reply = Parcel.obtain()
                try { binder.transact(999, data, reply, 0); reply.readException(); return reply.readInt() }
                finally { data.recycle(); reply.recycle() }
            }
            val before = count()
            for (action in listOf("vendor.cycle.UNKNOWN", "vendor.cycle.MESSENGER")) {
                val result = probeBikeEndpoint(context, endpoint(action))
                assertNull(result.protocol)
                assertNull(result.profile)
                assertTrue(result.outcome.contains("no telemetry commands"))
            }
            assertEquals(before, count())
        }
    }

    @Test fun selectedServicePersistsAndFeedsTheNormalSensorFlowsWithoutMotorControl() = runBlocking {
        val isolated = isolatedContext()
        val result = probeBikeEndpoint(context, endpoint("vendor.cycle.V1"))
        val store = BikeDiscoveryStore(isolated)
        assertTrue(store.select(checkNotNull(result.profile)))
        val restored = BikeDiscoveryStore(isolated).selected()
        assertEquals(result.profile, restored)
        val discovery = BikeServiceDiscovery(isolated)
        val sensor = DiscoveredBikeSensorInterface(isolated, checkNotNull(restored), discovery::connectionStatus)
        try {
            assertEquals(BikeTelemetrySample(1234.5f, 0f, 31f), firstBikeSample(sensor))
            assertTrue(discovery.manualStatus.value?.connected == true)
            assertEquals(restored, discovery.manualStatus.value?.profile)
            assertEquals("Affernet Bike connected", discovery.connection.value)
            assertNull(sensor.bikeControl)
            // The V1 fixture stops after one frame. A silent reader must lose its connected badge.
            assertEquals(0f, withTimeout(10_000) { sensor.power.first { it == 0f } })
            assertFalse(checkNotNull(discovery.manualStatus.value).connected)
            assertEquals(discovery.manualStatus.value?.message, discovery.connection.value)
        } finally { sensor.stop(); store.select(null) }
        assertNull(store.selected())
    }

    @Test fun scanningReusesTheActiveReaderAndSamplesBikeWattsEvenWithAnExternalMeter() = runBlocking {
        val isolated = isolatedContext()
        val current = endpoint("vendor.cycle.V1")
        val other = endpoint("vendor.cycle.UNKNOWN")
        val service = InstalledBikeService(current.packageName, current.className, "fixture", 0, "1",
            true, true, null, true, false, listOf(ServiceAction(current.action!!), ServiceAction(other.action!!)))
        val probes = mutableListOf<BikeServiceEndpoint>()
        val discovery = BikeServiceDiscovery(isolated, { BikeServiceInventory(listOf(service), emptyList()) }) {
            probes += it
            BikeProbeResult(it, outcome = "Unknown interface")
        }
        val sensor = object : SensorInterface {
            override val power = flowOf(233f)
            override val nativePower = flowOf(0f)
            override val cadence = flowOf(0f)
            override val resistance = flowOf(43f)
        }
        val profile = BikeServiceProfile(current, BikeProtocol.AffernetV1)
        discovery.connectionStatus(EquipmentStatus("Connected", connected = true, profile = profile))
        discovery.scan(sensor)
        val state = withTimeout(5_000) { discovery.state.first { !it.scanning } }
        assertEquals(listOf(other), probes)
        assertEquals(BikeTelemetrySample(0f, 0f, 43f), state.results.single { it.profile == profile }.sample)
        assertEquals("1 compatible service found", state.message)
    }

    @Test fun changedDescriptorIsRejectedWhenRestoringASavedService() = runBlocking {
        val status = kotlinx.coroutines.flow.MutableStateFlow("")
        val sensor = DiscoveredBikeSensorInterface(context,
            BikeServiceProfile(endpoint("vendor.cycle.UNKNOWN"), BikeProtocol.AffernetV1)) { status.value = it.message }
        val reading = async { sensor.power.first() }
        try {
            withTimeout(5_000) { status.first { it.contains("Service interface changed") } }
            assertFalse(reading.isCompleted)
        } finally { reading.cancelAndJoin(); sensor.stop() }
    }

    @Test fun completedScanSavesAndExportsUnknownInterfacesAndOnlySelectsVerifiedResults() = runBlocking {
        val isolated = isolatedContext()
        val inventory = collectBikeServiceInventory(isolated).let { it.copy(services = it.services.filter { s -> s.className == endpoint("").className }) }
        val discovery = BikeServiceDiscovery(isolated, { inventory })
        discovery.scan()
        val state = withTimeout(20_000) { discovery.state.first { !it.scanning } }
        assertEquals(state.toString(), 5, state.results.size)
        val unknown = state.results.first { it.endpoint.action == "vendor.cycle.UNKNOWN" }
        assertFalse(discovery.select(unknown))
        assertTrue(discovery.select(state.results.first { it.profile != null }))
        assertNotNull(BikeDiscoveryStore(isolated).selected())
        assertTrue(state.reportAvailable)
        val report = JSONObject(BikeDiscoveryStore(isolated).reportFile.readText())
        assertEquals(1, report.getJSONArray("services").length())
        assertEquals(5, report.getJSONArray("probes").length())
        assertTrue(report.toString().contains("vendor.cycle.UnknownInterface"))
        val exported = File(isolated.getExternalFilesDir(null), "export.json")
        discovery.exportReport(Uri.fromFile(exported))
        assertEquals(report.toString(), JSONObject(exported.readText()).toString())
        assertTrue(discovery.useAutomatic())
    }

    @Test fun cancellingScanWritesAPartialReportAndAllowsAnotherRun() = runBlocking<Unit> {
        val isolated = isolatedContext()
        val inventory = collectBikeServiceInventory(isolated).let { it.copy(services = it.services.filter { s -> s.className == endpoint("").className }) }
        val entered = CompletableDeferred<Unit>()
        var reads = 0
        val discovery = BikeServiceDiscovery(isolated, { reads++; inventory }) {
            entered.complete(Unit)
            awaitCancellation()
        }
        discovery.scan()
        withTimeout(5_000) { entered.await() }
        assertSame(inventory, discovery.passiveInventory())
        assertEquals(1, reads)
        assertFalse(discovery.useAutomatic())
        assertFalse(discovery.setAfferFree(true))
        discovery.cancel()
        val state = withTimeout(5_000) { discovery.state.first { !it.scanning } }
        assertTrue(state.message.contains("cancelled"))
        assertTrue(state.reportAvailable)
        assertTrue(JSONObject(BikeDiscoveryStore(isolated).reportFile.readText()).getString("status").contains("cancelled"))
        discovery.scan()
        assertTrue(discovery.state.value.scanning)
        discovery.cancel()
        withTimeout(5_000) { discovery.state.first { !it.scanning } }
    }

    @Test fun recognizedInterfaceWithoutTelemetryCannotBeSelected() = runBlocking {
        val result = withTimeout(8_000) { probeBikeEndpoint(context, endpoint("vendor.cycle.SILENT")) }
        assertEquals(BikeProtocol.AffernetV1, result.protocol)
        assertNull(result.profile)
        assertNull(result.sample)
        assertTrue(result.outcome.contains("timed out"))
    }
}
