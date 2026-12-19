// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.FileObserver;
import android.provider.ContactsContract;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * s26-fix: Android's calls, shown on iOS. iOS has no modem, so while iOS is in front a ringing
 * call is written to the guest's /private/var/tmp/idroid-call/ring (caller name or number) and
 * idroid-installd shows an alert ('P' on the quick-actions FIFO). Its buttons come back as the
 * file "answer" there: answer or decline the call through Telecom (ANSWER_PHONE_CALLS), or open
 * Android's own call screen. Without the guest's alert the call screen is opened at once, as
 * before. Needs READ_PHONE_STATE; the caller's number needs READ_CALL_LOG, the name READ_CONTACTS.
 */
final class CallAlert {
    private static final String TAG = "iDroidCall";
    private final Activity activity;
    private File dir;  // the guest's /private/var/tmp/idroid-call, set once the activity has a context
    private FileObserver observer;
    private boolean registered;
    private boolean ringing;
    private String shownFor;  // what the guest alert shows, null if none

    CallAlert(Activity activity) {
        this.activity = activity;
    }

    private boolean granted(String permission) {
        return activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    void start() {
        if (registered || !granted(Manifest.permission.READ_PHONE_STATE)) return;
        if (dir == null) dir = new File(Device.PHONE.home(activity), "root/private/var/tmp/idroid-call");
        try {
            activity.registerReceiver(receiver, new IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED));
            registered = true;
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot watch calls", e);
            return;
        }
        dir.mkdirs();
        observer = new FileObserver(dir.getPath(), FileObserver.MOVED_TO | FileObserver.CLOSE_WRITE) {
            @Override public void onEvent(int event, String path) {
                if ("answer".equals(path)) activity.runOnUiThread(CallAlert.this::readAnswer);
            }
        };
        observer.startWatching();
        // Already ringing when iOS came to the front.
        TelephonyManager tm = activity.getSystemService(TelephonyManager.class);
        try {
            if (Build.VERSION.SDK_INT >= 31 && tm != null && tm.getCallStateForSubscription() == TelephonyManager.CALL_STATE_RINGING)
                onRinging(null);
        } catch (RuntimeException ignored) {
        }
    }

    void stop() {
        if (!registered) return;
        registered = false;
        try { activity.unregisterReceiver(receiver); } catch (RuntimeException ignored) { }
        if (observer != null) observer.stopWatching();
        observer = null;
        dismiss();
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            String state = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
            if (TelephonyManager.EXTRA_STATE_RINGING.equals(state)) {
                onRinging(intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER));
            } else {
                ringing = false;
                dismiss();
            }
        }
    };

    /** Android sends the ringing broadcast twice, the second time with the number. */
    private void onRinging(String number) {
        if (activity.isFinishing()) return;
        String caller = number == null || number.isEmpty() ? "" : nameFor(number);
        if (ringing && (caller.isEmpty() || caller.equals(shownFor))) return;
        ringing = true;
        if (!showOnGuest(caller)) {
            activity.moveTaskToBack(true);  // no guest alert: Android's call screen at once
        }
    }

    private String nameFor(String number) {
        if (!granted(Manifest.permission.READ_CONTACTS)) return number;
        Uri uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number));
        try (Cursor c = activity.getContentResolver().query(uri,
                new String[] {ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null && !name.isEmpty()) return name + "\n" + number;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Contact lookup", e);
        }
        return number;
    }

    private boolean showOnGuest(String caller) {
        try {
            dir.mkdirs();
            new File(dir, "answer").delete();
            File tmp = new File(dir, ".ring");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(caller.getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(new File(dir, "ring"))) return false;
        } catch (java.io.IOException e) {
            Log.w(TAG, "Cannot write the call for iOS", e);
            return false;
        }
        if (!Installer.quickAction(activity, (byte) 'P')) return false;
        shownFor = caller;
        return true;
    }

    private void dismiss() {
        if (shownFor == null) return;
        shownFor = null;
        Installer.quickAction(activity, (byte) 'p');
        new File(dir, "ring").delete();
    }

    private void readAnswer() {
        File f = new File(dir, "answer");
        String answer;
        try {
            answer = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
        } catch (java.io.IOException e) {
            return;
        }
        f.delete();
        shownFor = null;
        if (!ringing) return;
        TelecomManager telecom = activity.getSystemService(TelecomManager.class);
        boolean canAct = telecom != null && granted(Manifest.permission.ANSWER_PHONE_CALLS);
        try {
            switch (answer) {
                case "answer":
                    if (canAct) {
                        telecom.acceptRingingCall();
                        return;  // the call goes on in Android; iOS stays in front
                    }
                    break;
                case "decline":
                    if (canAct && Build.VERSION.SDK_INT >= 28) {
                        telecom.endCall();
                        return;
                    }
                    break;
                default:
                    break;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Telecom " + answer, e);
        }
        activity.moveTaskToBack(true);  // "android", or nothing could be done from here
    }
}
