package com.rechargezone.agent;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** সার্ভারের /api/agent/... এর সাথে কথা বলে। */
final class Api {
    private Api() { }

    static JSONObject call(String base, String key, String method, String path, JSONObject body) throws Exception {
        URL url = new URL(base.replaceAll("/+$", "") + path);
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(40000);
        c.setRequestMethod(method);
        c.setRequestProperty("x-agent-key", key);
        c.setRequestProperty("Content-Type", "application/json");
        if (body != null) {
            c.setDoOutput(true);
            OutputStream os = c.getOutputStream();
            try { os.write(body.toString().getBytes("UTF-8")); } finally { os.close(); }
        }
        int code = c.getResponseCode();
        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String txt = "";
        if (is != null) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
            is.close();
            txt = bo.toString("UTF-8");
        }
        JSONObject j;
        try { j = new JSONObject(txt); } catch (Exception e) { j = new JSONObject(); }
        if (code >= 400) throw new Exception(j.optString("error", "HTTP " + code));
        return j;
    }
}
