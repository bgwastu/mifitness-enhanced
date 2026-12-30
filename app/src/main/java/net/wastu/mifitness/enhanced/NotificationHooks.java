package net.wastu.mifitness.enhanced;

import android.app.NotificationManager;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

final class NotificationHooks {

    private static final String TAG = "MiFitnessEnhanced/Notify";
    private static final String NOTIFY_SERVICE_CLASS = "com.xiaomi.fitness.notify.BaseNotifySyncService";

    static void install(ClassLoader cl, String sourceDir) {
        Class<?> serviceClass = XposedCtx.findClass(NOTIFY_SERVICE_CLASS, cl);
        if (serviceClass == null) {
            XposedCtx.log(TAG, NOTIFY_SERVICE_CLASS + " not found, notification hooks disabled");
            return;
        }

        AlarmBridge.install(cl);
        NavigationBridge.install(cl, sourceDir);

        boolean posted = XposedCtx.hookMethod(serviceClass, "onNotificationPosted",
                new Class<?>[]{StatusBarNotification.class}, chain -> {
                    try {
                        NotificationListenerService service = (NotificationListenerService) chain.getThisObject();
                        StatusBarNotification sbn = (StatusBarNotification) chain.getArg(0);
                        if (sbn != null) {
                            if (AlarmBridge.isFiringAlarmOrTimer(sbn)) {
                                AlarmBridge.onAlarmFiring(service, sbn);
                                return null;
                            }
                            if (NavigationBridge.isNavigationNotification(sbn)) {
                                NavigationBridge.onNavigationPosted(service, sbn);
                                return null;
                            }
                            if (isSilent(service, sbn)) {
                                return null;
                            }
                        }
                    } catch (Throwable t) {
                        XposedCtx.logErr(TAG, "onNotificationPosted hook failed", t);
                    }
                    return chain.proceed();
                });

        XposedCtx.hookMethod(serviceClass, "onNotificationRemoved",
                new Class<?>[]{StatusBarNotification.class, NotificationListenerService.RankingMap.class, int.class},
                chain -> {
                    try {
                        StatusBarNotification sbn = (StatusBarNotification) chain.getArg(0);
                        if (sbn != null) {
                            AlarmBridge.onNotificationRemoved(sbn);
                            NavigationBridge.onNavigationRemoved(sbn);
                        }
                    } catch (Throwable t) {
                        XposedCtx.logErr(TAG, "onNotificationRemoved hook failed", t);
                    }
                    return chain.proceed();
                });

        if (posted) {
            XposedCtx.log(TAG, "Hooked " + NOTIFY_SERVICE_CLASS);
        }
    }

    private static boolean isSilent(NotificationListenerService service, StatusBarNotification sbn) {
        NotificationListenerService.RankingMap rankingMap = service.getCurrentRanking();
        if (rankingMap == null) return false;
        NotificationListenerService.Ranking ranking = new NotificationListenerService.Ranking();
        if (!rankingMap.getRanking(sbn.getKey(), ranking)) return false;
        int importance = ranking.getImportance();
        return importance != NotificationManager.IMPORTANCE_UNSPECIFIED
                && importance < NotificationManager.IMPORTANCE_DEFAULT;
    }
}
