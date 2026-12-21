package com.rechargezone.agent;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;

/** সব সেটিংস (বিশেষ করে রিটেইলার PIN) ফোনের ভেতরে এনক্রিপ্ট করে রাখে। PIN কখনো সার্ভারে যায় না। */
final class Store {
    private static SharedPreferences sp;
    private Store() { }

    static synchronized SharedPreferences get(Context c) {
        if (sp == null) {
            try {
                Context app = c.getApplicationContext();
                MasterKey mk = new MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build();
                sp = EncryptedSharedPreferences.create(app, "agent_secure", mk,
                        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
            } catch (Exception e) {
                throw new RuntimeException("সুরক্ষিত স্টোরেজ চালু হয়নি: " + e.getMessage(), e);
            }
        }
        return sp;
    }
}
