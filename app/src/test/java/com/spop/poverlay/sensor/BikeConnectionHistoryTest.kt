package com.spop.poverlay.sensor

import com.spop.poverlay.sensor.discovery.BikeProtocol
import com.spop.poverlay.sensor.interfaces.EquipmentProvider
import org.junit.Assert.*
import org.junit.Test

class BikeConnectionHistoryTest {
    @Test fun `report preserves handoff order and suppresses consecutive retries`() {
        val history = BikeConnectionHistory()
        assertTrue(history.snapshot().isEmpty())
        history.problem(EquipmentProvider.Affernet, "telemetry timed out", BikeProtocol.AffernetBikePlus)
        history.problem(EquipmentProvider.Affernet, "Bike service bindService returned false", BikeProtocol.AffernetV1)
        repeat(100) { history.problem(EquipmentProvider.BuiltIn, "USB access required", waiting = true) }
        history.connected(EquipmentProvider.BuiltIn, null, " · USB")
        history.problem(EquipmentProvider.BuiltIn, "USB access required", waiting = true)
        val messages = history.snapshot()
        assertTrue(messages.all { it.matches(Regex("[0-9]{2}:[0-9]{2}:[0-9]{2} .{1,80}")) })
        assertEquals(listOf(
            "Affernet Bike+ failed · telemetry timed out",
            "Affernet Bike failed · bind rejected",
            "Built-in AfferFree waiting · USB access required",
            "Built-in AfferFree connected · USB",
            "Built-in AfferFree waiting · USB access required",
        ), messages.map { it.drop(9) })
    }

    @Test fun `bounded history never changes a previous snapshot`() {
        val history = BikeConnectionHistory()
        history.noServices()
        val first = history.snapshot()
        repeat(100) {
            history.retrying()
            history.connected(EquipmentProvider.SensorData, BikeProtocol.SensorData)
        }
        val latest = history.snapshot()
        assertEquals(12, latest.size)
        assertTrue(latest.first().endsWith("retrying without Affernet"))
        assertTrue(latest.last().endsWith("SensorData Bike connected"))
        assertTrue(first.single().endsWith("No accessible original Bike services"))
    }

    @Test fun `SensorData probe component and null binding failures remain distinguishable`() {
        val history = BikeConnectionHistory()
        val reasons = listOf("probe", "component", "null binding").map { "Bike SensorData unavailable ($it)" }
        for (reason in reasons) history.problem(EquipmentProvider.BuiltIn, reason)
        assertEquals(reasons, history.snapshot().map { it.substringAfter(" · ") })
    }

    @Test fun `untrusted text cannot reach a photo or inject extra lines`() {
        val privateText = "rider@example.org\nserial ABC123 · 01:02:03:04:05:06"
        val history = BikeConnectionHistory()
        history.problem(EquipmentProvider.Affernet, "Unsupported Binder interface $privateText")
        history.problem(EquipmentProvider.BuiltIn, "Bike SensorData unavailable (probe)$privateText", waiting = true)
        history.connected(EquipmentProvider.Installed, null, " · USB$privateText")
        assertEquals(listOf(
            "Affernet failed · wrong interface",
            "Built-in AfferFree waiting · connection error",
            "Installed AfferFree connected",
        ), history.snapshot().map { it.drop(9) })
    }

    @Test fun `standalone AfferFree permission denial reason is preserved verbatim`() {
        val history = BikeConnectionHistory()
        history.problem(
            EquipmentProvider.Installed,
            com.spop.poverlay.sensor.interfaces.STANDALONE_AFFERFREE_PERMISSION_REASON,
        )
        assertEquals(
            listOf("Installed AfferFree failed · Standalone AfferFree permission not granted"),
            history.snapshot().map { it.drop(9) },
        )
    }
}
