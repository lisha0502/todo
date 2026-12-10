package io.github.lisha0502.todo;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Process;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Base64;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class MainActivity extends Activity {
  static final String HOME = "https://lisha0502.github.io/todo/";
  static final int PICK = 42;
  WebView web;
  ValueCallback<Uri[]> fileCb;

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    web = new WebView(this);
    setContentView(web);
    WebSettings s = web.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setDatabaseEnabled(true);
    s.setMediaPlaybackRequiresUserGesture(false);
    s.setAllowFileAccess(false);
    s.setUserAgentString(s.getUserAgentString() + " TodoListApp/1");
    web.addJavascriptInterface(new Bridge(), "TodoApp");
    web.setWebViewClient(new WebViewClient() {
      @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
        Uri u = r.getUrl();
        if ("lisha0502.github.io".equals(u.getHost())) return false;
        try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception e) {}
        return true;
      }
    });
    web.setWebChromeClient(new WebChromeClient() {
      @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
        if (fileCb != null) fileCb.onReceiveValue(null);
        fileCb = cb;
        try { startActivityForResult(p.createIntent(), PICK); }
        catch (Exception e) { fileCb = null; return false; }
        return true;
      }
    });
    if (b != null) web.restoreState(b); else web.loadUrl(HOME);
  }

  @Override protected void onSaveInstanceState(Bundle o) { super.onSaveInstanceState(o); web.saveState(o); }

  @Override protected void onActivityResult(int req, int res, Intent data) {
    if (req == PICK && fileCb != null) {
      fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
      fileCb = null; return;
    }
    super.onActivityResult(req, res, data);
  }

  @Override public void onBackPressed() {
    if (lockMode() != ActivityManager.LOCK_TASK_MODE_NONE) { web.evaluateJavascript("history.back()", null); return; }
    if (web.canGoBack()) web.goBack(); else moveTaskToBack(true);
  }

  @Override protected void onResume() { super.onResume(); web.onResume(); web.evaluateJavascript("window.onAndroidResume&&onAndroidResume()", null); }
  @Override protected void onPause() { web.onPause(); super.onPause(); }

  int lockMode() {
    ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
    return am.getLockTaskModeState();
  }

  boolean hasUsage() {
    AppOpsManager ops = (AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
    int m = Build.VERSION.SDK_INT >= 29
      ? ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), getPackageName())
      : ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), getPackageName());
    return m == AppOpsManager.MODE_ALLOWED;
  }

  /** 하루(로컬 자정~자정) 동안 앞에 떠 있던 앱 시간 합계. 홈 화면(런처)과 시스템 UI는 뺀다. */
  String screenTime(String ymd) throws Exception {
    if (!hasUsage()) return "";
    String[] p = ymd.split("-");
    Calendar c = Calendar.getInstance();
    c.set(Integer.parseInt(p[0]), Integer.parseInt(p[1]) - 1, Integer.parseInt(p[2]), 0, 0, 0);
    c.set(Calendar.MILLISECOND, 0);
    long start = c.getTimeInMillis();
    long end = Math.min(start + 86400000L, System.currentTimeMillis());
    if (end <= start) return "{\"total\":0,\"apps\":[]}";
    PackageManager pm = getPackageManager();
    Set<String> skip = new HashSet<>();
    skip.add("com.android.systemui");
    Intent home = new Intent(Intent.ACTION_MAIN); home.addCategory(Intent.CATEGORY_HOME);
    for (ResolveInfo ri : pm.queryIntentActivities(home, 0)) skip.add(ri.activityInfo.packageName);
    UsageStatsManager usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
    UsageEvents ev = usm.queryEvents(start, end);
    UsageEvents.Event e = new UsageEvents.Event();
    Map<String, Long> per = new HashMap<>();
    String cur = null; long curStart = 0;
    while (ev.hasNextEvent()) {
      ev.getNextEvent(e);
      int t = e.getEventType(); String pkg = e.getPackageName(); long ts = e.getTimeStamp();
      if (t == UsageEvents.Event.ACTIVITY_RESUMED) {
        if (cur != null && !cur.equals(pkg)) add(per, cur, ts - curStart);
        if (cur == null || !cur.equals(pkg)) { cur = pkg; curStart = ts; }
      } else if (t == UsageEvents.Event.ACTIVITY_PAUSED || t == UsageEvents.Event.ACTIVITY_STOPPED) {
        if (cur != null && cur.equals(pkg)) { add(per, cur, ts - curStart); cur = null; }
      } else if (t == UsageEvents.Event.SCREEN_NON_INTERACTIVE || t == UsageEvents.Event.DEVICE_SHUTDOWN) {
        if (cur != null) { add(per, cur, ts - curStart); cur = null; }
      }
    }
    if (cur != null) add(per, cur, end - curStart);
    long total = 0;
    List<Map.Entry<String, Long>> list = new ArrayList<>();
    for (Map.Entry<String, Long> en : per.entrySet()) {
      if (skip.contains(en.getKey())) continue;
      total += en.getValue(); list.add(en);
    }
    list.sort((a, b2) -> Long.compare(b2.getValue(), a.getValue()));
    JSONArray apps = new JSONArray();
    for (int i = 0; i < Math.min(8, list.size()); i++) {
      Map.Entry<String, Long> en = list.get(i);
      long min = Math.round(en.getValue() / 60000.0);
      if (min < 1) break;
      String label = en.getKey();
      try { label = pm.getApplicationLabel(pm.getApplicationInfo(en.getKey(), 0)).toString(); } catch (Exception ignored) {}
      apps.put(new JSONObject().put("n", label).put("m", min));
    }
    return new JSONObject().put("total", Math.round(total / 60000.0)).put("apps", apps).toString();
  }

  static void add(Map<String, Long> m, String k, long v) { if (v > 0 && v < 86400000L) m.put(k, (m.containsKey(k) ? m.get(k) : 0L) + v); }

  class Bridge {
    @JavascriptInterface public boolean hasUsageAccess() { return hasUsage(); }
    @JavascriptInterface public void openUsageSettings() {
      runOnUiThread(() -> {
        try { startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:" + getPackageName()))); }
        catch (Exception e) { startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)); }
      });
    }
    @JavascriptInterface public String screenTime(String ymd) { try { return MainActivity.this.screenTime(ymd); } catch (Exception e) { return ""; } }
    @JavascriptInterface public boolean isPinned() { return lockMode() != ActivityManager.LOCK_TASK_MODE_NONE; }
    @JavascriptInterface public void lock(boolean on) {
      runOnUiThread(() -> {
        try {
          if (on) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
            if (lockMode() == ActivityManager.LOCK_TASK_MODE_NONE) startLockTask();
          } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            if (lockMode() != ActivityManager.LOCK_TASK_MODE_NONE) stopLockTask();
          }
        } catch (Exception ignored) {}
      });
    }
    @JavascriptInterface public String saveFile(String name, String mime, String b64) {
      try {
        byte[] data = Base64.decode(b64, Base64.DEFAULT);
        String where;
        if (Build.VERSION.SDK_INT >= 29) {
          ContentValues cv = new ContentValues();
          cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
          cv.put(MediaStore.Downloads.MIME_TYPE, mime == null || mime.isEmpty() ? "application/octet-stream" : mime);
          Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
          try (OutputStream os = getContentResolver().openOutputStream(u)) { os.write(data); }
          where = "다운로드 폴더";
        } else {
          File f = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), name);
          try (FileOutputStream os = new FileOutputStream(f)) { os.write(data); }
          where = f.getAbsolutePath();
        }
        final String msg = name + " → " + where;
        runOnUiThread(() -> Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show());
        return "ok";
      } catch (Exception e) { return ""; }
    }
  }
}
