// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;

/**
 * s26-fix: iOS has no modem, so Android's calls cannot reach its Phone app. While iOS is in
 * front, a ringing Android call sends iDroid to the background, so Android's own call screen
 * shows and the call can be answered at once. iOS keeps running. Needs READ_PHONE_STATE;
 * without it this does nothing.
 */
final class CallAlert {
    private final Activity activity;
    private Object callback;  // TelephonyCallback, API 31+

    CallAlert(Activity activity) {
        this.activity = activity;
    }

    void start() {
        if (Build.VERSION.SDK_INT < 31 || callback != null) return;
        if (activity.checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                != PackageManager.PERMISSION_GRANTED) return;
        TelephonyManager tm = activity.getSystemService(TelephonyManager.class);
        if (tm == null) return;
        Listener l = new Listener();
        try {
            tm.registerTelephonyCallback(activity.getMainExecutor(), l);
            callback = l;
        } catch (RuntimeException e) {
            android.util.Log.w("iDroidCall", "Cannot watch calls", e);
        }
    }

    void stop() {
        if (Build.VERSION.SDK_INT < 31 || callback == null) return;
        TelephonyManager tm = activity.getSystemService(TelephonyManager.class);
        if (tm != null) tm.unregisterTelephonyCallback((TelephonyCallback) callback);
        callback = null;
    }

    private final class Listener extends TelephonyCallback implements TelephonyCallback.CallStateListener {
        @Override public void onCallStateChanged(int state) {
            if (state == TelephonyManager.CALL_STATE_RINGING && !activity.isFinishing())
                activity.moveTaskToBack(true);
        }
    }
}
