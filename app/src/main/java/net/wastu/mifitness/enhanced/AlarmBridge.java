package net.wastu.mifitness.enhanced;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;

/**
 * Makes the band ring for Google Clock alarms and expired timers (ported to libxposed API 102).
 */
final class AlarmBridge {

    private static final String TAG = "MiFitnessEnhanced/Alarm";
    private static final String CLOCK_PKG = "com.google.android.deskclock";
    private static final String ALARM_SERVICE_CLASS = "com.xiaomi.fitness.devicesettings.common.alarm.AlarmConsoleService";
    private static final String CONSOLE_ALARM_CLASS = "com.android.deskclock.console.ConsoleAlarm";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static ClassLoader classLoader;
    private static Object alarmService;
    private static Field alarmIdField;
    private static Method alertMethod;
    private static Method dismissMethod;
    private static boolean binding;
    private static boolean bound;
    private static Runnable pendingAlert;

    private static String activeKey;
    private static int activeId = -1;
    private static Notification activeNotification;
    private static String handledKey;
    private static long handledAt;

    static void install(ClassLoader cl) {
        classLoader = cl;
        Class<?> serviceClass = XposedCtx.findClass(ALARM_SERVICE_CLASS, cl);
        if (serviceClass == null) {
            XposedCtx.log(TAG, ALARM_SERVICE_CLASS + " not found, alarm bridge disabled");
            return;
        }
        try {
            alarmIdField = serviceClass.getDeclaredField("mAlarmId");
            alarmIdField.setAccessible(true);
            Class<?> consoleAlarm = XposedCtx.findClass(CONSOLE_ALARM_CLASS, cl);
            if (consoleAlarm != null) {
                alertMethod = serviceClass.getDeclaredMethod("alert", consoleAlarm);
                alertMethod.setAccessible(true);
                dismissMethod = serviceClass.getDeclaredMethod("dismiss", consoleAlarm, boolean.class);
                dismissMethod.setAccessible(true);
            }
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "Failed resolving AlarmConsoleService members", t);
        }
        XposedCtx.hookMethod(serviceClass, "onCreate", new Class<?>[0], chain -> {
            Object res = chain.proceed();
            alarmService = chain.getThisObject();
            XposedCtx.log(TAG, "AlarmConsoleService created");
            return res;
        });
        XposedCtx.hookMethod(Service.class, "onDestroy", new Class<?>[0], chain -> {
            Object res = chain.proceed();
            if (alarmService != null && alarmService == chain.getThisObject()) {
                alarmService = null;
                bound = false;
                XposedCtx.log(TAG, "AlarmConsoleService destroyed");
            }
            return res;
        });
        boolean ok = XposedCtx.hookMethod(serviceClass, "onStartCommand",
                new Class<?>[]{Intent.class, int.class, int.class}, chain -> {
                    try {
                        Intent intent = (Intent) chain.getArg(0);
                        if (intent != null) {
                            int alarmId = intent.getIntExtra("alarm_id", -1);
                            boolean snooze = intent.getBooleanExtra("snooze", false);
                            MAIN.post(() -> onBandAction(alarmId, snooze));
                        }
                    } catch (Throwable t) {
                        XposedCtx.logErr(TAG, "onStartCommand hook failed", t);
                    }
                    return chain.proceed();
                });
        if (ok) {
            XposedCtx.log(TAG, "Hooked " + ALARM_SERVICE_CLASS);
        }
    }

    static boolean isFiringClockAlarm(StatusBarNotification sbn) {
        if (!CLOCK_PKG.equals(sbn.getPackageName())) {
            return false;
        }
        Notification n = sbn.getNotification();
        return n != null && Notification.CATEGORY_ALARM.equals(n.category) && n.fullScreenIntent != null;
    }

    static void onAlarmFiring(NotificationListenerService listener, StatusBarNotification sbn) {
        Context context = listener.getApplicationContext();
        MAIN.post(() -> {
            if (sbn.getKey().equals(handledKey) && System.currentTimeMillis() - handledAt < 5000) {
                return;
            }
            if (sbn.getKey().equals(activeKey)) {
                activeNotification = sbn.getNotification();
                return;
            }
            activeKey = sbn.getKey();
            activeId = (sbn.getKey().hashCode() & 0x7fffffff) % 1_000_000 + 1;
            activeNotification = sbn.getNotification();
            int id = activeId;
            long when = sbn.getNotification().when > 0 ? sbn.getNotification().when : System.currentTimeMillis();
            String label = labelOf(sbn.getNotification());
            XposedCtx.log(TAG, "Clock alarm firing: " + sbn.getKey() + " -> band alarm " + id + " \"" + label + "\"");
            withAlarmService(context, () -> alertBand(id, when, label));
        });
    }

    static void onNotificationRemoved(StatusBarNotification sbn) {
        if (!CLOCK_PKG.equals(sbn.getPackageName())) {
            return;
        }
        MAIN.post(() -> {
            if (activeKey == null || !activeKey.equals(sbn.getKey())) {
                return;
            }
            int id = activeId;
            clearActive();
            dismissBand(id);
        });
    }

    private static void onBandAction(int alarmId, boolean snooze) {
        if (alarmId == -1 || alarmId != activeId) {
            return;
        }
        Notification notification = activeNotification;
        handledKey = activeKey;
        handledAt = System.currentTimeMillis();
        clearActive();
        setAlarmId(-1);
        PendingIntent action = findClockAction(notification, snooze);
        if (action == null) {
            XposedCtx.log(TAG, "No clock action found for " + (snooze ? "snooze" : "dismiss"));
            return;
        }
        try {
            action.send();
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "Failed sending clock action", t);
        }
    }

    private static void clearActive() {
        activeKey = null;
        activeId = -1;
        activeNotification = null;
    }

    private static void alertBand(int id, long when, String label) {
        if (id != activeId || alarmService == null || alertMethod == null) {
            return;
        }
        try {
            Object consoleAlarm = newConsoleAlarm(id, when, label);
            setAlarmId(id);
            alertMethod.invoke(alarmService, consoleAlarm);
            XposedCtx.log(TAG, "Alerted band alarm " + id);
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "Failed alerting band", t);
        }
    }

    private static void dismissBand(int id) {
        if (alarmService == null || id == -1 || dismissMethod == null) {
            return;
        }
        try {
            dismissMethod.invoke(alarmService, newConsoleAlarm(id, 0L, null), Boolean.FALSE);
            setAlarmId(-1);
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "Failed dismissing band alarm", t);
        }
    }

    private static void setAlarmId(int id) {
        if (alarmService == null || alarmIdField == null) return;
        try {
            alarmIdField.setInt(alarmService, id);
        } catch (Throwable ignored) {
        }
    }

    private static Object newConsoleAlarm(int id, long when, String label) throws Exception {
        Class<?> clazz = Class.forName(CONSOLE_ALARM_CLASS, false, classLoader);
        Parcelable.Creator<?> creator = (Parcelable.Creator<?>) clazz.getField("CREATOR").get(null);
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeInt(id);
            parcel.writeLong(when);
            parcel.writeString(label);
            parcel.setDataPosition(0);
            return creator.createFromParcel(parcel);
        } finally {
            parcel.recycle();
        }
    }

    private static void withAlarmService(Context context, Runnable task) {
        if (!bound && !binding) {
            bind(context);
        }
        if (alarmService != null) {
            task.run();
            return;
        }
        pendingAlert = task;
    }

    private static void bind(Context context) {
        binding = true;
        Intent intent = new Intent().setComponent(new ComponentName(context.getPackageName(), ALARM_SERVICE_CLASS));
        boolean ok;
        try {
            ok = context.bindService(intent, new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder binder) {
                    onBound("connected");
                }

                @Override
                public void onNullBinding(ComponentName name) {
                    onBound("null binding");
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                }

                @Override
                public void onBindingDied(ComponentName name) {
                    bound = false;
                    try {
                        context.unbindService(this);
                    } catch (Throwable ignored) {
                    }
                }
            }, Context.BIND_AUTO_CREATE);
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "bindService threw", t);
            ok = false;
        }
        if (!ok) {
            binding = false;
            XposedCtx.log(TAG, "bindService to AlarmConsoleService failed");
        }
    }

    private static void onBound(String how) {
        binding = false;
        bound = true;
        XposedCtx.log(TAG, "Bound to AlarmConsoleService (" + how + "), instance=" + (alarmService != null));
        Runnable task = pendingAlert;
        pendingAlert = null;
        if (task != null && alarmService != null) {
            task.run();
        }
    }

    @SuppressWarnings("deprecation")
    private static String labelOf(Notification n) {
        Bundle extras = n.extras;
        if (extras == null) return "Alarm";
        CharSequence title = extras.getCharSequence(Notification.EXTRA_TITLE);
        if (title != null && title.length() > 0) return title.toString();
        Object metrics = extras.get("android.metrics");
        if (metrics instanceof List && !((List<?>) metrics).isEmpty()
                && ((List<?>) metrics).get(0) instanceof Bundle) {
            CharSequence label = ((Bundle) ((List<?>) metrics).get(0)).getCharSequence("label");
            return label != null && label.length() > 0 ? label.toString() : "Timer";
        }
        return "Alarm";
    }

    private static PendingIntent findClockAction(Notification n, boolean snooze) {
        if (n == null || n.actions == null || n.actions.length == 0) return null;
        Notification.Action snoozeAction = null;
        Notification.Action dismissAction = null;
        for (Notification.Action action : n.actions) {
            String title = action.title != null ? action.title.toString().toLowerCase(Locale.ROOT) : "";
            if (title.contains("snooze") || title.startsWith("add") || title.startsWith("+")) {
                snoozeAction = action;
            } else if (title.contains("dismiss") || title.contains("stop")) {
                dismissAction = action;
            }
        }
        if (snoozeAction == null && dismissAction == null && n.actions.length >= 2) {
            snoozeAction = n.actions[0];
            dismissAction = n.actions[n.actions.length - 1];
        }
        Notification.Action chosen = snooze ? snoozeAction : dismissAction;
        if (chosen == null && !snooze) {
            chosen = n.actions[n.actions.length - 1];
        }
        return chosen != null ? chosen.actionIntent : null;
    }
}
