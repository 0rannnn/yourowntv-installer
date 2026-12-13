package com.gathin.kit;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * The launcher's Troubleshooting card asks this app (which holds the TV's ADB permission) for two things:
 * com.gathin.kit.action.REMOTE_ON, the TV's ADB on port 5555 for the computer (reached through Tailscale), and
 * com.gathin.kit.action.REPORT, the troubleshooting report (Kit.writeReport). Only on a TV that has our launcher.
 * And the quick panel's Restart: com.gathin.kit.action.REBOOT restarts the whole TV, but only when the request
 * carries a PendingIntent made by the launcher (which no other app can forge) and the launcher is signed like this app.
 * The quick panel's Assistant toggle, com.gathin.kit.action.ASSISTANT with "on" true or false, and the launcher's
 * nightly memory cleanup, com.gathin.kit.action.CLEANUP, are checked the same way.
 */
public class RemoteReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            context.getPackageManager().getPackageInfo("com.gathin.tvhome", 0);
        } catch (Exception notInstalled) {
            return;
        }
        String action = intent.getAction();
        if (("com.gathin.kit.action.REBOOT".equals(action) || "com.gathin.kit.action.ASSISTANT".equals(action)
                || "com.gathin.kit.action.CLEANUP".equals(action))
                && !fromLauncher(context, intent)) return;
        boolean on = intent.getBooleanExtra("on", true);
        PendingResult pending = goAsync();
        Context app = context.getApplicationContext();
        new Thread(() -> {
            try {
                Kit kit = new Kit(app);
                if ("com.gathin.kit.action.REMOTE_ON".equals(action)) kit.openRemoteAdb();
                else if ("com.gathin.kit.action.REPORT".equals(action)) kit.writeReport();
                else if ("com.gathin.kit.action.REBOOT".equals(action)) kit.reboot();
                else if ("com.gathin.kit.action.ASSISTANT".equals(action)) kit.setAssistant(on);
                else if ("com.gathin.kit.action.CLEANUP".equals(action)) kit.cleanup();
            } finally {
                pending.finish();
            }
        }, "kit-remote").start();
    }

    private static boolean fromLauncher(Context context, Intent intent) {
        try {
            android.app.PendingIntent auth = intent.getParcelableExtra("auth");
            if (auth == null || !"com.gathin.tvhome".equals(auth.getCreatorPackage())) return false;
            return context.getPackageManager().checkSignatures(context.getPackageName(), "com.gathin.tvhome")
                    == android.content.pm.PackageManager.SIGNATURE_MATCH;
        } catch (Exception e) {
            return false;
        }
    }
}
