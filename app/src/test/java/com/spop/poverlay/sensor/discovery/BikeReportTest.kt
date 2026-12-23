package com.spop.poverlay.sensor.discovery

import com.spop.poverlay.sensor.interfaces.EquipmentProvider
import com.spop.poverlay.sensor.interfaces.EquipmentStatus
import com.spop.poverlay.sensor.metrics.WorkoutMetrics
import com.spop.poverlay.sensor.metrics.TreadMetricsResult
import org.junit.Assert.*
import org.junit.Test

class BikeReportTest {
    @Test fun auroraChecksShowOnlyStockActionsAndDistinguishBlockedAndUnknown() {
        val pkg = "com.onepeloton.affernetservice"
        val stock = service(pkg, "AffernetService", ServiceAction("$pkg.IAuroraInterface"),
            ServiceAction(BikeProtocol.AffernetBikePlus.action))
        val standalone = service("org.afferfree", "BikeService", ServiceAction("$pkg.ITreadInterface"))
        val result = TreadMetricsResult("Access denied")
        val inventory = BikeServiceInventory(listOf(stock, standalone), emptyList())
        val checks = treadServiceChecks(inventory, result).toMap()
        assertEquals("visible · accessible", checks["IAuroraInterface"])
        assertEquals("not seen", checks["ITreadInterface"])
        assertEquals("Access denied", checks["Observation"])
        assertFalse(stock.reportLine(treadPlus = true).contains("Bike+"))
        val blocked = inventory.copy(services = listOf(stock.copy(permissionGranted = false)))
        assertEquals("visible · blocked", treadServiceChecks(blocked, result).toMap()["IAuroraInterface"])
        val limited = inventory.copy(notes = listOf("Manifest actions unavailable for $pkg: IOException"))
        for (unavailable in listOf(null, limited, inventory.copy(services = listOf(standalone)))) {
            assertEquals("unknown", treadServiceChecks(unavailable, result).toMap()["ITreadInterface"])
        }
        val fallback = treadServiceChecks(null, result) { action ->
            if (action == "$pkg.IAuroraInterface") "resolved · accessible" else null
        }.toMap()
        assertEquals("resolved · accessible", fallback["IAuroraInterface"])
        assertEquals("unknown", fallback["ITreadInterface"])
    }

    private fun service(pkg: String, name: String, vararg actions: ServiceAction) =
        InstalledBikeService(pkg, name, pkg, 100, "1.2 (3)", enabled = true, exported = true,
            permission = null, permissionGranted = true, system = true, actions = actions.toList())

    @Test fun prioritizesFixedComponentEvenWhenDisabledAndKeepsAlternativeProviders() {
        val sensor = service("com.peloton.service.SensorData", "com.peloton.sensor.SensorService",
            ServiceAction(BikeProtocol.SensorData.action, listOf(SENSOR_DATA_BIKE_CATEGORY)))
            .copy(enabled = false, permissionGranted = false)
        val alternate = service("vendor.test", "Foo", ServiceAction(BikeProtocol.AffernetV1.action))
        val metrics = service("com.onepeloton.workoutservices.app", "MetricsService")
        val unrelated = service("some.private.app", "ProcessMetricsJobService")
        val inventory = BikeServiceInventory(listOf(unrelated, metrics, alternate, sensor), emptyList())
        assertEquals(listOf(sensor, alternate, metrics), reportServices(inventory, BikeDiscoveryState()))
        assertEquals("service.SensorData/SensorService · disabled, denied · BIKE · 1.2", sensor.reportLine())
        assertTrue(alternate.reportLine().contains("V1"))
        assertFalse(sensor.copy(actions = listOf(ServiceAction(BikeProtocol.SensorData.action))).reportLine().contains("BIKE"))
    }

    @Test fun preservesTheWaitingReasonWithoutCopyingRawExceptions() {
        val status = EquipmentStatus("Built-in AfferFree · Bike SensorData unavailable (null binding)",
            provider = EquipmentProvider.BuiltIn)
        assertEquals(status.message, status.summary())
        assertEquals("Waiting for equipment", EquipmentStatus("Waiting for equipment").summary())
        assertEquals("Built-in AfferFree · connection error", status.copy(message = "Built-in AfferFree · /home/user/private").summary())
        assertEquals("Selected service · permission denied", EquipmentStatus("Selected service unavailable: Permission Denial: secret").summary())
    }

    @Test fun liveTreadPlusReportHasTheActiveProviderInTheHeader() {
        val aurora = org.afferfree.Machine.AURORA
        val status = EquipmentStatus.TreadPlus.copy(message = "Affernet connected · Tread+ read only", connected = true)
        assertEquals(status.message, status.summary(aurora))
        assertEquals(EquipmentStatus.TreadPlus.message, status.copy(connected = false).summary(aurora))
        assertEquals(EquipmentStatus.TreadPlus.message, status.copy(controller = null).summary(aurora))
    }

    @Test fun prioritizesWorkoutMetricsEvenWhenBlockedAndIgnoresUnrelatedMetricsApps() {
        val metrics = service(WorkoutMetrics.PACKAGE_NAME, "com.onepeloton.workoutservices.metrics.MetricsService",
            ServiceAction(WorkoutMetrics.ACTION)).copy(permission = WorkoutMetrics.PERMISSION, permissionGranted = false)
        val unrelated = metrics.copy(packageName = "some.private.app")
        val otherService = service(WorkoutMetrics.PACKAGE_NAME, "WorkoutService")
        val alternate = service("vendor.test", "Foo", ServiceAction(BikeProtocol.AffernetV1.action))
        for (candidate in listOf(metrics, metrics.copy(actions = emptyList()), metrics.copy(className = "NewReader"))) {
            val inventory = BikeServiceInventory(listOf(otherService, unrelated, alternate, candidate), emptyList())
            assertEquals(listOf(candidate, alternate, otherService), reportServices(inventory, BikeDiscoveryState()))
            assertTrue(candidate.reportLine().contains("denied"))
        }
    }
}
