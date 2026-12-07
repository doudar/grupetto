package com.spop.poverlay.overlay

import android.app.AlertDialog
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import com.spop.poverlay.control.TreadGradeControl
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

internal suspend fun showTreadApprovalRequests(
    context: Context,
    control: TreadGradeControl,
    requests: Flow<TreadGradeControl.Request?>,
    overlay: Boolean = false
) {
    requests.collectLatest { request ->
        if (request == null) return@collectLatest
        if (overlay && Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(context)) return@collectLatest
        val access = if (control.canSetGrade) "This client can change simulated incline."
            else "This client can manage the workout session. Physical incline is read-only."
        val dialog = AlertDialog.Builder(context, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Allow this client for this workout?")
            .setMessage("${request.label}\n\n$access")
            .setPositiveButton("Allow") { _, _ -> control.decide(request, true) }
            .setNegativeButton("Deny") { _, _ -> control.decide(request, false) }
            .setOnCancelListener { control.decide(request, false) }
            .create()
        if (overlay) {
            @Suppress("DEPRECATION")
            dialog.window?.setType(if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else WindowManager.LayoutParams.TYPE_PHONE)
        }
        try {
            dialog.show()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
            awaitCancellation()
        } catch (_: WindowManager.BadTokenException) {
            control.decide(request, false)
        } finally {
            if (dialog.isShowing) dialog.dismiss()
        }
    }
}
