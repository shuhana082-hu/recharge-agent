package com.rechargezone.agent;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * সার্ভার থেকে অর্ডার নিয়ে USSD চালিয়ে রিচার্জ করে, ফলাফল সার্ভারকে জানায়।
 * নিরাপত্তার নিয়ম:
 *  - উত্তর পরিষ্কার না বুঝলে "unknown" পাঠায় (সার্ভার নিজে থেকে রিফান্ড করে না, অ্যাডমিন যাচাই করে)।
 *  - রিপোর্ট না যাওয়া পর্যন্ত নতুন অর্ডার নেয় না।
 *  - ফোন/অ্যাপ বন্ধ হয়ে গেলে ফেরার পর আধখাওয়া অর্ডার "unknown" হিসেবে জানায়।
 */
public class AgentService extends Service {
    static volatile boolean running = false;
    private static final ArrayDeque<String> LOG = new ArrayDeque<>();
    private Thread worker;
    private PowerManager.WakeLock wl;

    static synchronized void log(String s) {
        String t = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        LOG.addFirst(t + "  " + s);
        while (LOG.size() > 60) LOG.removeLast();
    }

    static synchronized String logText() {
        StringBuilder b = new StringBuilder();
        for (String l : LOG) b.append(l).append('\n');
        return b.toString();
    }

    @Override
    public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("agent", "এজেন্ট চলছে", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "agent")
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("রিচার্জ এজেন্ট চালু")
                .setContentText("অর্ডারের অপেক্ষায় আছে")
                .setOngoing(true).build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(1, n);

        if (!running) {
            running = true;
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "agent:wl");
            wl.acquire();
            worker = new Thread(new Runnable() { @Override public void run() { loop(); } }, "agent");
            worker.start();
            log("এজেন্ট চালু হলো");
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        if (worker != null) worker.interrupt();
        if (wl != null && wl.isHeld()) wl.release();
        log("এজেন্ট বন্ধ হলো");
        super.onDestroy();
    }

    /* ---------------- মূল লুপ ---------------- */
    private void loop() {
        SharedPreferences p = Store.get(this);
        recoverInflight(p);
        boolean lastOk = true;
        while (running) {
            String base = p.getString("url", "");
            String key = p.getString("key", "");
            String op = p.getString("op", "gp");
            long sleepMs = 10000;
            try {
                if (base.isEmpty() || key.isEmpty()) {
                    log("সার্ভারের লিংক বা এজেন্ট কী সেট করা নেই");
                    sleepMs = 15000;
                } else if (!flushPending(p, base, key)) {
                    sleepMs = 10000; // আগের রিপোর্ট না যাওয়া পর্যন্ত নতুন অর্ডার নয়
                } else {
                    JSONObject cfg = Api.call(base, key, "GET", "/api/agent/config", null);
                    if (!lastOk) { log("সার্ভারের সাথে সংযোগ ফিরেছে"); lastOk = true; }
                    sleepMs = Math.max(5, cfg.optInt("pollSec", 10)) * 1000L;
                    if (cfg.optBoolean("enabled", false)) {
                        JSONObject r = Api.call(base, key, "POST", "/api/agent/claim", new JSONObject().put("operator", op));
                        JSONObject o = r.optJSONObject("order");
                        if (o != null) { handle(p, base, key, cfg, o); sleepMs = 8000; }
                    }
                }
            } catch (Exception e) {
                if (lastOk) log("সার্ভার সমস্যা: " + e.getMessage());
                lastOk = false;
                sleepMs = 15000;
            }
            try { Thread.sleep(sleepMs); } catch (InterruptedException ie) { break; }
        }
    }

    private void handle(SharedPreferences p, String base, String key, JSONObject cfg, JSONObject o) throws Exception {
        String id = o.getString("id");
        String no = o.optString("no");
        String number = o.optString("number");
        int amount = o.optInt("amount");
        String ussd = o.getString("ussd");
        String pin = p.getString("pin", "");

        if (ussd.contains("{pin}")) {
            if (pin.isEmpty()) {
                savePending(p, id, "unknown", "ফোনে PIN সেট করা নেই");
                log("⚠️ #" + no + " PIN সেট নেই, যাচাইয়ে পাঠানো হলো");
                flushPending(p, base, key);
                return;
            }
            ussd = ussd.replace("{pin}", pin);
        }
        p.edit().putString("inflight", id).commit();
        log("#" + no + " → " + number + " ৳" + amount + " পাঠানো হচ্ছে…");

        Ussd.Result r = Ussd.send(this, ussd, p.getInt("subId", -1), 60);
        String text = r.text != null ? r.text : (r.error != null ? r.error : "");
        String result = classify(r, cfg);

        savePending(p, id, result, text);       // আগে লিখে রাখি, নেট না থাকলেও হারাবে না
        p.edit().remove("inflight").commit();
        log("#" + no + " ফলাফল: " + label(result) + " — " + shorten(text));
        flushPending(p, base, key);
    }

    /* ---------------- ফলাফল বোঝা ---------------- */
    private static String classify(Ussd.Result r, JSONObject cfg) {
        if (r.error != null || r.text == null) return "unknown";
        String t = r.text.toLowerCase(Locale.ROOT);
        if (hasAny(t, cfg.optJSONArray("failWords"))) return "failed";   // আগে ব্যর্থ দেখি ("unsuccessful" এ "success" আছে)
        if (hasAny(t, cfg.optJSONArray("successWords"))) return "success";
        return "unknown";
    }

    private static boolean hasAny(String t, JSONArray words) {
        if (words == null) return false;
        for (int i = 0; i < words.length(); i++) {
            String w = words.optString(i, "").trim().toLowerCase(Locale.ROOT);
            if (!w.isEmpty() && t.contains(w)) return true;
        }
        return false;
    }

    private static String label(String r) {
        return "success".equals(r) ? "সফল" : ("failed".equals(r) ? "ব্যর্থ" : "অস্পষ্ট (যাচাই দরকার)");
    }

    private static String shorten(String s) {
        String x = s.replace('\n', ' ');
        return x.length() > 80 ? x.substring(0, 80) + "…" : x;
    }

    /* ---------------- রিপোর্ট না হারানোর ব্যবস্থা ---------------- */
    private void savePending(SharedPreferences p, String id, String result, String text) {
        try {
            JSONObject j = new JSONObject().put("id", id).put("result", result).put("text", text);
            p.edit().putString("pending", j.toString()).commit();
        } catch (Exception ignored) { }
    }

    private boolean flushPending(SharedPreferences p, String base, String key) {
        String s = p.getString("pending", "");
        if (s.isEmpty()) return true;
        try {
            JSONObject j = new JSONObject(s);
            JSONObject body = new JSONObject().put("orderId", j.getString("id"))
                    .put("result", j.getString("result")).put("response", j.optString("text"));
            Api.call(base, key, "POST", "/api/agent/report", body);
            p.edit().remove("pending").commit();
            log("রিপোর্ট সার্ভারে গেছে");
            return true;
        } catch (Exception e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            if (m.contains("এজেন্টের হাতে নেই") || m.contains("পাওয়া যায়নি")) { // সার্ভার আর চায় না
                p.edit().remove("pending").commit();
                return true;
            }
            log("রিপোর্ট পাঠানো যায়নি, আবার চেষ্টা হবে: " + m);
            return false;
        }
    }

    // অ্যাপ/ফোন বন্ধ হওয়ার সময় যে অর্ডার চলছিল, তার ফল অজানা
    private void recoverInflight(SharedPreferences p) {
        String id = p.getString("inflight", "");
        if (!id.isEmpty()) {
            if (p.getString("pending", "").isEmpty()) savePending(p, id, "unknown", "অ্যাপ বা ফোন বন্ধ হয়েছিল, রিচার্জ হয়েছে কি না যাচাই করুন");
            p.edit().remove("inflight").commit();
            log("⚠️ আগের একটা অর্ডার আধখাওয়া ছিল, যাচাইয়ে পাঠানো হবে");
        }
    }
}
