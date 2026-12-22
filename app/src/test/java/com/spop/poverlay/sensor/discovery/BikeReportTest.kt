package com.spop.poverlay.sensor.discovery

import com.spop.poverlay.sensor.interfaces.EquipmentProvider
import com.spop.poverlay.sensor.interfaces.EquipmentStatus
import com.spop.poverlay.sensor.metrics.WorkoutMetrics
import org.junit.Assert.*
import org.junit.Test

class BikeReportTest {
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
