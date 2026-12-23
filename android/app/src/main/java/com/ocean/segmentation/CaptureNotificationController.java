package com.ocean.segmentation;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.Icon;
import android.os.Build;

/**
 * 原廠相機自動化通知控制器：建立通知 channel、前景狀態通知與錯誤通知。
 */
public final class CaptureNotificationController {

    private static final String CHANNEL_ID = "capture_status";
    private static final int NOTIF_ONGOING_ID = 1001;
    private static final int NOTIF_ERROR_ID = 1002;

    private final Context context;

    // 建立通知控制器並建立 Android O 以上的通知通道。
    public CaptureNotificationController(Context context) {
        this.context = context.getApplicationContext();
        createNotificationChannel();
    }

    // 建立前景服務通知通道（Android O 以上）。
    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager)
                    context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "自動拍照狀態", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("顯示自動拍照狀態與停止按鈕");
            nm.createNotificationChannel(channel);
        }
    }

    // 檢查是否有通知權限可顯示前景/錯誤通知。
    private boolean canNotify() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        NotificationManager nm = (NotificationManager)
                context.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm != null && nm.areNotificationsEnabled();
    }

    // 顯示「自動拍照中」的持續性前景通知。
    public void showOngoing(String text) {
        if (!canNotify()) return;
        try {
            Intent openIntent = new Intent(context, MainActivity.class);
            openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent contentIntent = PendingIntent.getActivity(
                    context, 1, openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Intent stopIntent = new Intent(context, CaptureAccessibilityService.class);
            stopIntent.setAction(CaptureAccessibilityService.ACTION_STOP);
            PendingIntent stopPending = PendingIntent.getService(
                    context, 2, stopIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Notification.Action stopAction = new Notification.Action.Builder(
                    Icon.createWithResource(context, android.R.drawable.ic_media_pause),
                    "停止自動拍照", stopPending).build();

            Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(context, CHANNEL_ID)
                    : new Notification.Builder(context);
            builder.setSmallIcon(android.R.drawable.ic_menu_camera)
                    .setContentTitle("自動拍照 50MP")
                    .setContentText(text)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(contentIntent)
                    .addAction(stopAction);
            NotificationManager nm = (NotificationManager)
                    context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ONGOING_ID, builder.build());
        } catch (Exception e) {
            SessionLog.log(context, "showOngoingNotification failed: " + e);
        }
    }

    // 顯示拍照錯誤通知並附上原因。
    public void showError(String message) {
        if (!canNotify()) return;
        try {
            Intent openIntent = new Intent(context, MainActivity.class);
            openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent contentIntent = PendingIntent.getActivity(
                    context, 3, openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(context, CHANNEL_ID)
                    : new Notification.Builder(context);
            builder.setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle("自動拍照已停止")
                    .setContentText(message)
                    .setStyle(new Notification.BigTextStyle().bigText(message))
                    .setAutoCancel(true)
                    .setContentIntent(contentIntent);
            NotificationManager nm = (NotificationManager)
                    context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ERROR_ID, builder.build());
        } catch (Exception ignored) {
        }
    }

    // 取消正在顯示的拍照通知。
    public void cancelOngoing() {
        try {
            NotificationManager nm = (NotificationManager)
                    context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ONGOING_ID);
        } catch (Exception ignored) {
        }
    }
}
