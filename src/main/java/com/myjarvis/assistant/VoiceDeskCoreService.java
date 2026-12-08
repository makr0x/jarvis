package com.myjarvis.assistant;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Handler;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.Locale;

public class VoiceDeskCoreService extends AccessibilityService {
    private static volatile VoiceDeskCoreService instance;
    private final Handler handler = new Handler();

    public static boolean isEnabled() { return instance != null; }

    @Override public void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override public void onDestroy() {
        if (instance == this) instance = null;
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    public static boolean execute(String command) {
        VoiceDeskCoreService service = instance;
        if (service == null || command == null) return false;
        service.executeCommand(command);
        return true;
    }

    public void executeCommand(String command) {
        String cmd = command.toLowerCase(Locale.ROOT).replace('ё', 'е');
        if (cmd.contains("закрой все") || cmd.contains("закрыть все")
                || cmd.contains("очисти все") || cmd.contains("закрой приложения")
                || cmd.contains("вкладки")) {
            closeAllRecentApps();
        } else if (cmd.contains("телеграм") || cmd.contains("телегу")) {
            launchApp("org.telegram.messenger");
        } else if (cmd.contains("гугл") || cmd.contains("браузер") || cmd.contains("хром")) {
            launchApp("com.android.chrome");
        } else if (cmd.contains("incy") || cmd.contains("впн") || cmd.contains("vpn")) {
            launchAppByLabel("incy");
        }
    }

    private void launchApp(String packageName) {
        Intent launchIntent = getPackageManager().getLaunchIntentForPackage(packageName);
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(launchIntent);
        }
    }

    private void launchAppByLabel(String fragment) {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_LAUNCHER);
        for (android.content.pm.ResolveInfo info : getPackageManager().queryIntentActivities(intent, 0)) {
            String label = String.valueOf(info.loadLabel(getPackageManager())).toLowerCase(Locale.ROOT);
            if (label.contains(fragment)) {
                Intent launch = getPackageManager().getLaunchIntentForPackage(info.activityInfo.packageName);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(launch);
                }
                return;
            }
        }
    }

    private void closeAllRecentApps() {
        performGlobalAction(GLOBAL_ACTION_RECENTS);
        handler.postDelayed(() -> {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return;
            clickText(root, "Закрыть все");
            clickText(root, "Очистить все");
            clickText(root, "Закрыть всё");
            clickText(root, "Очистить всё");
            root.recycle();
        }, 700);
    }

    private void clickText(AccessibilityNodeInfo root, String text) {
        for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(text)) {
            if (node != null && node.isClickable()) node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            if (node != null) node.recycle();
        }
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() {}
}
