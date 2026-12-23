package org.afferfree;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** One opt-in stock callback check. Never start this from a sensor loop or the main thread. */
public final class ControllerProbe implements ServiceConnection {
    private static final String STOCK = "com.onepeloton.affernetservice";
    private static final ComponentName SERVICE = new ComponentName(STOCK, STOCK + ".AffernetService");
    // A blocked Binder call is not interruptible. Bound both the caller's wait and the number
    // of outstanding sessions. A late registration still goes through the unregister path.
    private static final ThreadPoolExecutor IO = new ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS,
            new SynchronousQueue<>());
    private final CountDownLatch connected = new CountDownLatch(1);
    private final ControllerCallback callback;
    private volatile IBinder remote;

    private ControllerProbe(ControllerCallback callback) { this.callback = callback; }

    public static String action(Machine machine) {
        return switch (machine) {
            case AURORA -> STOCK + ".IAuroraInterface";
            case CAESAR -> STOCK + ".ICaesarInterface";
            case PHOENIX -> STOCK + ".phoenix.IPhoenixInterface";
            default -> null;
        };
    }

    static boolean supported(Machine machine, int version) {
        if (action(machine) == null) return false;
        return switch (version) {
            case 2040444, 2040490, 3000001 -> machine != Machine.PHOENIX;
            case 3004001, 3006002 -> true;
            default -> false;
        };
    }

    public static String inspect(Context context, Machine machine) {
        if (action(machine) == null) return "No verified callback";
        Context app = context.getApplicationContext();
        Future<String> task;
        try {
            task = IO.submit(() -> bind(app, machine));
        } catch (RejectedExecutionException busy) {
            return "Callback check already running";
        }
        try {
            return task.get(3500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            return "Check cancelled";
        } catch (TimeoutException timeout) {
            return "Callback check timed out";
        } catch (ExecutionException failed) {
            return "Callback check unavailable";
        } finally {
            task.cancel(true);
        }
    }

    @SuppressWarnings("deprecation")
    private static String bind(Context context, Machine machine) throws InterruptedException {
        PackageManager pm = context.getPackageManager();
        try {
            int version = pm.getPackageInfo(STOCK, 0).versionCode;
            if (!supported(machine, version)) return "Unverified service version · skipped";
            Intent intent = new Intent(action(machine)).setPackage(STOCK);
            var match = pm.resolveService(intent, 0);
            if (match == null || match.serviceInfo == null || !match.serviceInfo.exported
                    || !SERVICE.equals(new ComponentName(match.serviceInfo.packageName, match.serviceInfo.name))) {
                return "Stock action unavailable";
            }
            ControllerProbe connection = new ControllerProbe(new ControllerCallback(machine, version));
            try {
                if (!context.bindService(intent.setComponent(SERVICE), connection, Context.BIND_AUTO_CREATE)) {
                    return "Stock binding refused";
                }
                if (!connection.connected.await(1000, TimeUnit.MILLISECONDS) || connection.remote == null) {
                    return "Stock service did not connect";
                }
                return observe(connection.remote, machine, version, context.getPackageName(),
                        connection.callback, 1800);
            } finally {
                try { context.unbindService(connection); } catch (IllegalArgumentException ignored) {}
            }
        } catch (PackageManager.NameNotFoundException absent) {
            return "Stock service unavailable";
        } catch (SecurityException denied) {
            return "Stock binding blocked";
        } catch (RemoteException disconnected) {
            return "Stock service disconnected";
        }
    }

    static String observe(IBinder service, Machine machine, int version, String client,
                          ControllerCallback callback, long timeout) throws RemoteException, InterruptedException {
        String action = action(machine);
        if (!supported(machine, version) || !action.equals(service.getInterfaceDescriptor())) {
            return "Unverified interface · skipped";
        }
        if (Thread.interrupted()) throw new InterruptedException();
        String name = version == 2040444 ? null : client;
        try {
            if (!registration(service, action, callback, name, true)) return "Registration unsupported";
            return callback.await(timeout);
        } finally {
            callback.finish("Check ended");
            registration(service, action, callback, name, false);
        }
    }

    private static boolean registration(IBinder service, String action, IBinder callback,
                                        String name, boolean add) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(action);
            data.writeStrongBinder(callback);
            if (name != null) data.writeString(name);
            if (!service.transact(add ? 1 : 2, data, reply, 0)) return false;
            reply.readException();
            return true;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        if (SERVICE.equals(name)) remote = binder;
        connected.countDown();
    }

    @Override public void onServiceDisconnected(ComponentName name) {
        callback.finish("Stock service disconnected");
        connected.countDown();
    }

    @Override public void onNullBinding(ComponentName name) { onServiceDisconnected(name); }
    @Override public void onBindingDied(ComponentName name) { onServiceDisconnected(name); }
}
