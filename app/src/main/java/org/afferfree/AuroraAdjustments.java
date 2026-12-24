package org.afferfree;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.DialogInterface;
import android.os.Build;
import android.os.PowerManager;
import android.os.UserManager;
import android.widget.Toast;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import org.afferfree.AuroraGuard.Offer;
import org.afferfree.AuroraGuard.Step;

/** Foreground, local user actions only. Nothing here is reachable via an exported command API. */
public final class AuroraAdjustments {
    private AuroraAdjustments() {}

    public static boolean supported() {
        AuroraGuard guard = ControllerProbe.localGuard();
        return guard != null && guard.supported();
    }

    @SuppressLint("ObsoleteSdkInt") // This source is shared with the Android 5 client.
    private static boolean foreground(Activity screen) {
        if (Build.VERSION.SDK_INT < 24 || screen.isFinishing() || screen.isDestroyed()) return false;
        try {
            return screen.getSystemService(PowerManager.class).isInteractive()
                    && screen.getSystemService(UserManager.class).isUserUnlocked()
                    && !screen.getSystemService(KeyguardManager.class).isDeviceLocked()
                    && !screen.getSystemService(KeyguardManager.class).isKeyguardLocked()
                    && AuroraReader.identified(screen);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static String label(Offer offer, Step step) {
        String target = BigDecimal.valueOf(offer.position().target(step), 1).toPlainString();
        return switch (step) {
            case SLOWER -> "Decrease speed to " + target + " mph";
            case FASTER -> "Increase speed to " + target + " mph";
            case LOWER -> "Lower incline to " + target + "%";
            case HIGHER -> "Raise incline to " + target + "%";
        };
    }

    public static void show(Activity screen) {
        if (!foreground(screen) || !screen.hasWindowFocus()) return;
        AuroraGuard guard = ControllerProbe.localGuard();
        Offer offer = guard == null ? null : guard.offer();
        if (offer == null) {
            new AlertDialog.Builder(screen).setTitle("Tread+ adjustment unavailable")
                    .setMessage("Use the console. Adjustments require a verified unlock, safety key, runner and steady moving belt.")
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        List<Step> steps = new ArrayList<>();
        for (Step step : Step.values()) if (offer.position().allows(step)) steps.add(step);
        String[] labels = new String[steps.size()];
        for (int i = 0; i < steps.size(); i++) labels[i] = label(offer, steps.get(i));
        AlertDialog choices = new AlertDialog.Builder(screen).setTitle("Adjust Tread+ by one step")
                .setItems(labels, (d, index) -> confirm(screen, guard, offer, steps.get(index)))
                .setNegativeButton(android.R.string.cancel, null).show();
        choices.getListView().setFilterTouchesWhenObscured(true);
    }

    private static void confirm(Activity screen, AuroraGuard guard, Offer offer, Step step) {
        AlertDialog dialog = new AlertDialog.Builder(screen).setTitle(label(offer, step) + "?")
                .setMessage("This changes the running treadmill. Use the physical stop button to stop.")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Apply one step", null).show();
        var button = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        button.setFilterTouchesWhenObscured(true);
        button.setOnClickListener(view -> {
            button.setEnabled(false);
            boolean sent = view.hasWindowFocus() && foreground(screen)
                    && ControllerProbe.localGuard() == guard && guard.apply(offer, step);
            dialog.dismiss();
            Toast.makeText(screen, sent ? "Request sent. Check the console." :
                    "Adjustment unavailable. Use the console.", Toast.LENGTH_LONG).show();
        });
    }
}
