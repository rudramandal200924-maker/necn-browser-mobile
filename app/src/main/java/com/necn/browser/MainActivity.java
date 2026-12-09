package com.necn.browser;

import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewFeature;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;

public class MainActivity extends AppCompatActivity {

    private static final String FIREBASE_URL =
            "https://necn-browser-sync-default-rtdb.asia-southeast1.firebasedatabase.app/history/rudra_sync.json";

    private Spinner engineSpinner;
    private Spinner vpnSpinner;
    private EditText urlBar;
    private LinearLayout tabStrip;
    private FrameLayout webContainer;

    private final List<TabItem> tabs = new ArrayList<>();
    private int currentTabIndex = -1;

    private final List<JSONObject> historyLog = new ArrayList<>();
    private volatile boolean isPushing = false;
    private volatile int vpnRequestId = 0;

    private final Map<String, String> vpnCountries = new LinkedHashMap<>();

    private static class TabItem {
        WebView webView;
        String title;
        boolean isIncognito;

        TabItem(WebView wv, String t, boolean inc) {
            webView = wv;
            title = t;
            isIncognito = inc;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        engineSpinner = findViewById(R.id.engineSpinner);
        vpnSpinner = findViewById(R.id.vpnSpinner);
        urlBar = findViewById(R.id.urlBar);
        tabStrip = findViewById(R.id.tabStrip);
        webContainer = findViewById(R.id.webContainer);

        // 3 Core Search Engines
        String[] engines = {"Google", "DuckDuckGo", "Bing"};
        ArrayAdapter<String> engAdapter = createDarkAdapter(engines, Color.parseColor("#cdd6f4"));
        engineSpinner.setAdapter(engAdapter);

        // Built-in Country VPN List (Ditto PC Version)
        vpnCountries.put("VPN: OFF", null);
        vpnCountries.put("VPN: USA", "US");
        vpnCountries.put("VPN: Singapore", "SG");
        vpnCountries.put("VPN: Germany", "DE");
        vpnCountries.put("VPN: UK", "GB");
        vpnCountries.put("VPN: Japan", "JP");

        String[] vpnLabels = vpnCountries.keySet().toArray(new String[0]);
        ArrayAdapter<String> vpnAdapter = createDarkAdapter(vpnLabels, Color.parseColor("#cdd6f4"));
        vpnSpinner.setAdapter(vpnAdapter);
        vpnSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                onVpnChanged(vpnLabels[position]);
            }
            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });

        urlBar.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO ||
                    (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                navigateToInput();
                return true;
            }
            return false;
        });

        findViewById(R.id.btnBack).setOnClickListener(v -> {
            WebView wv = getCurrentWebView();
            if (wv != null && wv.canGoBack()) wv.goBack();
        });

        findViewById(R.id.btnFwd).setOnClickListener(v -> {
            WebView wv = getCurrentWebView();
            if (wv != null && wv.canGoForward()) wv.goForward();
        });

        findViewById(R.id.btnReload).setOnClickListener(v -> {
            WebView wv = getCurrentWebView();
            if (wv != null) wv.reload();
        });

        findViewById(R.id.btnHome).setOnClickListener(v -> {
            WebView wv = getCurrentWebView();
            if (wv != null) wv.loadUrl("https://www.google.com");
        });

        findViewById(R.id.btnNewTab).setOnClickListener(v ->
                addNewTab("https://www.google.com", "New Tab", false));

        findViewById(R.id.btnIncognito).setOnClickListener(v ->
                addNewTab("https://duckduckgo.com", "Incognito", true));

        findViewById(R.id.btnHistory).setOnClickListener(v -> openHistoryDialog());

        pullHistoryFromCloud(null);
        addNewTab("https://www.google.com", "Home", false);
    }

    private ArrayAdapter<String> createDarkAdapter(String[] items, int textColor) {
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(
                this, android.R.layout.simple_spinner_item, items) {
            @Override
            public View getView(int pos, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(pos, convertView, parent);
                tv.setTextColor(textColor);
                tv.setTextSize(11.5f);
                return tv;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        return adapter;
    }

    private void onVpnChanged(String label) {
        vpnRequestId++;
        final int reqId = vpnRequestId;
        final String countryCode = vpnCountries.get(label);
        Executor mainExec = getMainExecutor();

        if (countryCode == null) {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                ProxyController.getInstance().clearProxyOverride(mainExec, () -> {});
            }
            vpnSpinner.setBackgroundColor(Color.parseColor("#252536"));
            return;
        }

        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            Toast.makeText(this, "Device WebView proxy override support nahi karta", Toast.LENGTH_SHORT).show();
            vpnSpinner.setSelection(0);
            return;
        }

        vpnSpinner.setBackgroundColor(Color.parseColor("#2e2a1e"));
        Toast.makeText(this, "Connecting to " + label + "...", Toast.LENGTH_SHORT).show();

        new Thread(() -> {
            String[] apiUrls = {
                "https://api.proxyscrape.com/v2/?request=displayproxies&protocol=http&timeout=4000&country=" + countryCode + "&ssl=yes&anonymity=elite,anonymous",
                "https://api.proxyscrape.com/v2/?request=displayproxies&protocol=http&timeout=5000&country=" + countryCode
            };
            List<String> candidates = new ArrayList<>();
            for (String api : apiUrls) {
                try {
                    HttpURLConnection conn = (HttpURLConnection) new URL(api).openConnection(Proxy.NO_PROXY);
                    conn.setConnectTimeout(6000);
                    conn.setReadTimeout(6000);
                    BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                    String line;
                    while ((line = br.readLine()) != null) {
                        line = line.trim();
                        if (line.contains(":") && !candidates.contains(line)) {
                            candidates.add(line);
                        }
                    }
                    br.close();
                    conn.disconnect();
                } catch (Exception ignored) {}
                if (candidates.size() >= 15) break;
            }

            for (String proxyAddr : candidates) {
                if (reqId != vpnRequestId) return;
                try {
                    String[] parts = proxyAddr.split(":", 2);
                    String host = parts[0];
                    int port = Integer.parseInt(parts[1]);
                    try (Socket sock = new Socket()) {
                        sock.connect(new InetSocketAddress(host, port), 2200);
                    }
                    if (reqId == vpnRequestId) {
                        runOnUiThread(() -> applyProxy(label, proxyAddr));
                    }
                    return;
                } catch (Exception ignored) {}
            }

            if (reqId == vpnRequestId) {
                runOnUiThread(() -> {
                    vpnSpinner.setSelection(0);
                    vpnSpinner.setBackgroundColor(Color.parseColor("#252536"));
                    Toast.makeText(this, label + " ke free servers busy hain. Dobara try karein.", Toast.LENGTH_SHORT).show();
                });
            }
        }).start();
    }

    private void applyProxy(String label, String proxyAddr) {
        if (!label.equals(vpnSpinner.getSelectedItem().toString())) return;
        ProxyConfig config = new ProxyConfig.Builder()
                .addProxyRule(proxyAddr)
                .addDirect()
                .build();
        ProxyController.getInstance().setProxyOverride(config, getMainExecutor(), () -> {
            vpnSpinner.setBackgroundColor(Color.parseColor("#1e3329"));
            Toast.makeText(this, "Connected: " + label, Toast.LENGTH_SHORT).show();
        });
    }

    private WebView getCurrentWebView() {
        if (currentTabIndex >= 0 && currentTabIndex < tabs.size()) {
            return tabs.get(currentTabIndex).webView;
        }
        return null;
    }

    private void addNewTab(String initialUrl, String label, boolean incognito) {
        WebView wv = new WebView(this);
        WebSettings ws = wv.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setSupportZoom(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);

        if (incognito) {
            ws.setCacheMode(WebSettings.LOAD_NO_CACHE);
            ws.setSaveFormData(false);
            ws.setDomStorageEnabled(false);
        } else {
            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
            ws.setDomStorageEnabled(true);
        }

        final TabItem tab = new TabItem(wv, incognito ? "🕵️ " + label : label, incognito);

        wv.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                String pageTitle = view.getTitle();
                if (pageTitle == null || pageTitle.trim().isEmpty()) pageTitle = "Page";
                tab.title = (tab.isIncognito ? "🕵️ " : "") +
                        (pageTitle.length() > 14 ? pageTitle.substring(0, 14) : pageTitle);
                refreshTabStrip();

                if (getCurrentWebView() == view) {
                    urlBar.setText(url);
                }

                if (tab.isIncognito || url == null || url.equals("about:blank")) return;

                synchronized (historyLog) {
                    if (!historyLog.isEmpty()) {
                        String lastUrl = historyLog.get(historyLog.size() - 1).optString("url", "");
                        if (url.equals(lastUrl)) return;
                    }
                    try {
                        JSONObject entry = new JSONObject();
                        entry.put("title", pageTitle.length() > 60 ? pageTitle.substring(0, 60) : pageTitle);
                        entry.put("url", url);
                        entry.put("time", new SimpleDateFormat("dd-MMM hh:mm a", Locale.US).format(new Date()));
                        entry.put("device", "Mobile");
                        historyLog.add(entry);
                        while (historyLog.size() > 200) {
                            historyLog.remove(0);
                        }
                    } catch (Exception ignored) {}
                }
                pushHistoryToCloud();
            }
        });

        wv.loadUrl(initialUrl);
        tabs.add(tab);
        switchToTab(tabs.size() - 1);
    }

    private void switchToTab(int index) {
        if (index < 0 || index >= tabs.size()) return;
        currentTabIndex = index;
        webContainer.removeAllViews();

        TabItem active = tabs.get(index);
        webContainer.addView(active.webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        String u = active.webView.getUrl();
        urlBar.setText(u != null ? u : "");

        if (active.isIncognito) {
            urlBar.setBackgroundColor(Color.parseColor("#2b1e38"));
            urlBar.setTextColor(Color.parseColor("#f5c2e7"));
        } else {
            urlBar.setBackgroundColor(Color.parseColor("#1e1e2e"));
            urlBar.setTextColor(Color.parseColor("#ffffff"));
        }
        refreshTabStrip();
    }

    private void closeTab(int index) {
        if (tabs.size() <= 1) return;
        TabItem removed = tabs.remove(index);
        removed.webView.destroy();
        if (currentTabIndex >= tabs.size()) {
            currentTabIndex = tabs.size() - 1;
        }
        switchToTab(currentTabIndex);
    }

    private void refreshTabStrip() {
        tabStrip.removeAllViews();
        for (int i = 0; i < tabs.size(); i++) {
            final int idx = i;
            TabItem t = tabs.get(i);

            LinearLayout chip = new LinearLayout(this);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setBackgroundColor(i == currentTabIndex
                    ? Color.parseColor("#252536") : Color.parseColor("#181825"));
            chip.setPadding(16, 8, 12, 8);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, 6, 0);
            chip.setLayoutParams(lp);

            TextView titleTv = new TextView(this);
            titleTv.setText(t.title);
            titleTv.setTextColor(i == currentTabIndex
                    ? Color.WHITE : Color.parseColor("#a6adc8"));
            titleTv.setTextSize(12f);
            titleTv.setOnClickListener(v -> switchToTab(idx));
            chip.addView(titleTv);

            if (tabs.size() > 1) {
                TextView closeTv = new TextView(this);
                closeTv.setText("  ✕");
                closeTv.setTextColor(Color.parseColor("#f38ba8"));
                closeTv.setTextSize(12f);
                closeTv.setOnClickListener(v -> closeTab(idx));
                chip.addView(closeTv);
            }
            tabStrip.addView(chip);
        }
    }

    private void navigateToInput() {
        String text = urlBar.getText().toString().trim();
        if (text.isEmpty()) return;

        String targetUrl;
        if (text.contains(".") && !text.contains(" ")) {
            targetUrl = text.startsWith("http://") || text.startsWith("https://")
                    ? text : "https://" + text;
        } else {
            String eng = engineSpinner.getSelectedItem().toString();
            String base = "https://www.google.com/search?q=";
            if ("DuckDuckGo".equals(eng)) base = "https://duckduckgo.com/?q=";
            else if ("Bing".equals(eng)) base = "https://www.bing.com/search?q=";
            targetUrl = base + text.replace(" ", "+");
        }
        WebView wv = getCurrentWebView();
        if (wv != null) wv.loadUrl(targetUrl);
    }

    private void pushHistoryToCloud() {
        isPushing = true;
        final JSONArray arr = new JSONArray();
        synchronized (historyLog) {
            for (JSONObject obj : historyLog) arr.put(obj);
        }
        new Thread(() -> {
            try {
                JSONObject root = new JSONObject();
                root.put("items", arr);
                HttpURLConnection conn = (HttpURLConnection) new URL(FIREBASE_URL).openConnection(Proxy.NO_PROXY);
                conn.setRequestMethod("PUT");
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);
                conn.setDoOutput(true);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(root.toString().getBytes(StandardCharsets.UTF_8));
                }
                conn.getResponseCode();
                conn.disconnect();
            } catch (Exception ignored) {
            } finally {
                isPushing = false;
            }
        }).start();
    }

    private void pullHistoryFromCloud(Runnable onDone) {
        if (isPushing) return;
        new Thread(() -> {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(FIREBASE_URL).openConnection(Proxy.NO_PROXY);
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);
                BufferedReader br = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                conn.disconnect();

                if (isPushing) return;
                String raw = sb.toString().trim();
                List<JSONObject> parsed = new ArrayList<>();
                if (!raw.equals("null") && !raw.isEmpty()) {
                    if (raw.startsWith("{")) {
                        JSONObject root = new JSONObject(raw);
                        if (root.has("items") && root.get("items") instanceof JSONArray) {
                            JSONArray arr = root.getJSONArray("items");
                            for (int i = 0; i < arr.length(); i++) {
                                if (arr.get(i) instanceof JSONObject) parsed.add(arr.getJSONObject(i));
                            }
                        } else {
                            Iterator<String> keys = root.keys();
                            while (keys.hasNext()) {
                                Object val = root.get(keys.next());
                                if (val instanceof JSONObject) parsed.add((JSONObject) val);
                            }
                        }
                    } else if (raw.startsWith("[")) {
                        JSONArray arr = new JSONArray(raw);
                        for (int i = 0; i < arr.length(); i++) {
                            if (arr.get(i) instanceof JSONObject) parsed.add(arr.getJSONObject(i));
                        }
                    }
                }
                synchronized (historyLog) {
                    historyLog.clear();
                    historyLog.addAll(parsed);
                }
                if (onDone != null) runOnUiThread(onDone);
            } catch (Exception ignored) {}
        }).start();
    }

    private void openHistoryDialog() {
        pullHistoryFromCloud(() -> {
            List<JSONObject> reversed = new ArrayList<>();
            synchronized (historyLog) {
                for (int i = historyLog.size() - 1; i >= 0; i--) {
                    reversed.add(historyLog.get(i));
                }
            }
            String[] labels = new String[reversed.size()];
            for (int i = 0; i < reversed.size(); i++) {
                JSONObject item = reversed.get(i);
                labels[i] = "[" + item.optString("device", "Sync") + " • " +
                        item.optString("time", "") + "] " + item.optString("title", "Page");
            }

            new AlertDialog.Builder(this)
                    .setTitle("Cloud Synced History (" + reversed.size() + ")")
                    .setItems(labels, (dialog, which) -> {
                        String url = reversed.get(which).optString("url", "");
                        if (!url.isEmpty()) addNewTab(url, "Synced Tab", false);
                    })
                    .setNegativeButton("Clear All", (d, w) -> {
                        synchronized (historyLog) {
                            historyLog.clear();
                        }
                        pushHistoryToCloud();
                        Toast.makeText(this, "PC + Mobile History Cleared", Toast.LENGTH_SHORT).show();
                    })
                    .setNeutralButton("Delete Last", (d, w) -> {
                        synchronized (historyLog) {
                            if (!historyLog.isEmpty()) historyLog.remove(historyLog.size() - 1);
                        }
                        pushHistoryToCloud();
                    })
                    .setPositiveButton("Close", null)
                    .show();
        });
    }

    @Override
    public void onBackPressed() {
        WebView wv = getCurrentWebView();
        if (wv != null && wv.canGoBack()) {
            wv.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
