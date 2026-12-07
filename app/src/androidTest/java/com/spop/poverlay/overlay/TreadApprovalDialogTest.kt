package com.spop.poverlay.overlay

import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withText
import com.spop.poverlay.control.TreadGradeControl
import kotlinx.coroutines.launch
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class TreadApprovalDialogTest {
    @Test fun runnerCanDenyThenApproveANewConnection() {
        val control = TreadGradeControl(125, 5)
        ActivityScenario.launch(ComponentActivity::class.java).use { activity ->
            activity.onActivity {
                it.lifecycleScope.launch { showTreadApprovalRequests(it, control, control.request) }
            }
            control.beginRequest("ble:01#first")
            onView(withText("Deny")).inRoot(isDialog()).perform(click())
            assertNull(control.controller.value)
            val next = requireNotNull(control.beginRequest("dircon:/192.0.2.10:5000#second"))
            onView(withText("Allow")).inRoot(isDialog()).perform(click())
            assertSame(next, control.controller.value)
        }
    }
}
