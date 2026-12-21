package com.rechargezone.agent;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.telephony.TelephonyManager;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** একটা USSD কোড চালিয়ে উত্তরের লেখা ফেরত দেয়। (একবারে এক ধাপের কোডের জন্য) */
final class Ussd {
    static final class Result {
        volatile String text;   // অপারেটরের উত্তর
        volatile String error;  // পাঠানো/উত্তর আনতে সমস্যা হলে
    }
    private Ussd() { }

    static Result send(Context c, String code, int subId, int timeoutSec) {
        final Result r = new Result();
        if (c.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            r.error = "CALL_PHONE অনুমতি দেওয়া নেই";
            return r;
        }
        TelephonyManager tm = (TelephonyManager) c.getSystemService(Context.TELEPHONY_SERVICE);
        if (subId >= 0) tm = tm.createForSubscriptionId(subId);
        final CountDownLatch latch = new CountDownLatch(1);
        try {
            tm.sendUssdRequest(code, new TelephonyManager.UssdResponseCallback() {
                @Override
                public void onReceiveUssdResponse(TelephonyManager t, String request, CharSequence response) {
                    r.text = String.valueOf(response);
                    latch.countDown();
                }

                @Override
                public void onReceiveUssdResponseFailed(TelephonyManager t, String request, int failureCode) {
                    r.error = "USSD ব্যর্থ (কোড " + failureCode + ")";
                    latch.countDown();
                }
            }, new Handler(Looper.getMainLooper()));
            if (!latch.await(timeoutSec, TimeUnit.SECONDS)) r.error = "সময় শেষ, উত্তর আসেনি";
        } catch (Exception e) {
            r.error = "USSD পাঠানো যায়নি: " + e.getMessage();
        }
        return r;
    }
}
