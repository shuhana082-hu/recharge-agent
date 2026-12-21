package com.rechargezone.agent;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.text.InputType;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** সেটআপ স্ক্রিন: সার্ভারের লিংক, এজেন্ট কী, রিটেইলার PIN, অপারেটর ও SIM বেছে এজেন্ট চালু/বন্ধ করা। */
public class MainActivity extends Activity {
    private static final String[] OPS = {"gp", "robi", "bl", "airtel", "tt"};
    private static final String[] OPN = {"গ্রামীণফোন", "রবি", "বাংলালিংক", "এয়ারটেল", "টেলিটক"};

    private EditText url, key, pin, balCode;
    private Spinner opSp, simSp;
    private TextView status, logView;
    private final List<Integer> subIds = new ArrayList<>();
    private final Handler h = new Handler(Looper.getMainLooper());

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private TextView label(LinearLayout root, String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(14);
        v.setPadding(0, dp(12), 0, dp(2));
        root.addView(v);
        return v;
    }

    private EditText edit(LinearLayout root, String hint, boolean secret) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(secret ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD) : InputType.TYPE_CLASS_TEXT);
        root.addView(e);
        return e;
    }

    private Button button(LinearLayout root, String t, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(t);
        b.setOnClickListener(l);
        root.addView(b);
        return b;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(32));
        sv.addView(root);
        setContentView(sv);

        TextView title = new TextView(this);
        title.setText("রিচার্জ এজেন্ট");
        title.setTextSize(22);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);

        status = new TextView(this);
        status.setTextSize(16);
        status.setPadding(0, dp(6), 0, dp(6));
        root.addView(status);

        label(root, "সার্ভারের লিংক (যেমন https://xxxx.onrender.com)");
        url = edit(root, "https://", false);
        label(root, "এজেন্ট কী (Render-এর AGENT_KEY)");
        key = edit(root, "", true);
        label(root, "রিটেইলার PIN (শুধু এই ফোনে এনক্রিপ্ট হয়ে থাকে)");
        pin = edit(root, "", true);
        label(root, "এই ফোনের সিম কোন অপারেটরের?");
        opSp = new Spinner(this);
        opSp.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, OPN));
        root.addView(opSp);
        label(root, "কোন SIM দিয়ে USSD চলবে?");
        simSp = new Spinner(this);
        root.addView(simSp);
        label(root, "পরীক্ষার USSD কোড (যেমন ব্যালেন্স চেকের কোড)");
        balCode = edit(root, "*XXX#", false);

        button(root, "সেভ করুন", new View.OnClickListener() { @Override public void onClick(View v) { save(); toast("সেভ হয়েছে"); } });
        button(root, "USSD পরীক্ষা (উত্তর নিচের লগে দেখুন)", new View.OnClickListener() { @Override public void onClick(View v) { testUssd(); } });
        button(root, "▶ এজেন্ট চালু করুন", new View.OnClickListener() { @Override public void onClick(View v) {
            save();
            startForegroundService(new Intent(MainActivity.this, AgentService.class));
        } });
        button(root, "■ এজেন্ট বন্ধ করুন", new View.OnClickListener() { @Override public void onClick(View v) {
            stopService(new Intent(MainActivity.this, AgentService.class));
        } });
        button(root, "ব্যাটারি সেভার বন্ধ করার সেটিং (জরুরি)", new View.OnClickListener() { @Override public void onClick(View v) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        } });

        label(root, "লগ");
        logView = new TextView(this);
        logView.setTextSize(12);
        logView.setTypeface(Typeface.MONOSPACE);
        root.addView(logView);

        requestAll();
        loadSims();
        loadSaved();
        tick();
    }

    private void requestAll() {
        List<String> need = new ArrayList<>();
        String[] perms = Build.VERSION.SDK_INT >= 33
                ? new String[]{Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE, Manifest.permission.POST_NOTIFICATIONS}
                : new String[]{Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE};
        for (String p : perms) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), 1);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        loadSims();
        loadSaved();
    }

    private void loadSims() {
        List<String> names = new ArrayList<>();
        subIds.clear();
        names.add("ডিফল্ট SIM");
        subIds.add(-1);
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
            SubscriptionManager sm = (SubscriptionManager) getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
            List<SubscriptionInfo> l = sm.getActiveSubscriptionInfoList();
            if (l != null) {
                for (SubscriptionInfo si : l) {
                    names.add("SIM " + (si.getSimSlotIndex() + 1) + " — " + si.getDisplayName() + " (" + si.getCarrierName() + ")");
                    subIds.add(si.getSubscriptionId());
                }
            }
        }
        simSp.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names));
    }

    private void loadSaved() {
        SharedPreferences p = Store.get(this);
        url.setText(p.getString("url", ""));
        key.setText(p.getString("key", ""));
        pin.setText(p.getString("pin", ""));
        balCode.setText(p.getString("bal", ""));
        String op = p.getString("op", "gp");
        for (int i = 0; i < OPS.length; i++) if (OPS[i].equals(op)) opSp.setSelection(i);
        int sub = p.getInt("subId", -1);
        for (int i = 0; i < subIds.size(); i++) if (subIds.get(i) == sub) simSp.setSelection(i);
    }

    private int selectedSub() {
        int i = simSp.getSelectedItemPosition();
        return (i >= 0 && i < subIds.size()) ? subIds.get(i) : -1;
    }

    private void save() {
        Store.get(this).edit()
                .putString("url", url.getText().toString().trim())
                .putString("key", key.getText().toString().trim())
                .putString("pin", pin.getText().toString().trim())
                .putString("bal", balCode.getText().toString().trim())
                .putString("op", OPS[opSp.getSelectedItemPosition()])
                .putInt("subId", selectedSub())
                .apply();
    }

    private void testUssd() {
        save();
        final String code = balCode.getText().toString().trim().replace("{pin}", pin.getText().toString().trim());
        final int sub = selectedSub();
        if (code.isEmpty()) { toast("আগে পরীক্ষার কোড লিখুন"); return; }
        AgentService.log("পরীক্ষা: USSD পাঠানো হচ্ছে…");
        new Thread(new Runnable() { @Override public void run() {
            Ussd.Result r = Ussd.send(MainActivity.this, code, sub, 45);
            AgentService.log("পরীক্ষার উত্তর: " + (r.text != null ? r.text.replace('\n', ' ') : r.error));
        } }).start();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private void tick() {
        status.setText(AgentService.running ? "🟢 এজেন্ট চলছে" : "⚪ এজেন্ট বন্ধ");
        logView.setText(AgentService.logText());
        h.postDelayed(new Runnable() { @Override public void run() { tick(); } }, 2000);
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
