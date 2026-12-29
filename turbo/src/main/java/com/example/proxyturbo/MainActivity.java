package com.example.proxyturbo;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {
    private static final String CDN = "https://cdn.jsdelivr.net/gh/";
    private static final String RAW = "https://raw.githubusercontent.com/";
    // {مخزن, شاخه, فایل, نوع}
    private static final String[][] SOURCES = {
        {"TheSpeedX/PROXY-List", "master", "socks5.txt", "socks"},
        {"TheSpeedX/PROXY-List", "master", "http.txt", "http"},
        {"hookzof/socks5_list", "master", "proxy.txt", "socks"},
        {"monosans/proxy-list", "main", "proxies/socks5.txt", "socks"},
        {"monosans/proxy-list", "main", "proxies/http.txt", "http"},
    };
    private static final Pattern ADDRESS =
            Pattern.compile("^(?:\\w+://)?((?:\\d{1,3}\\.){3}\\d{1,3}):(\\d{1,5})");
    private static final int MAX_TESTS = 2000;
    private static final int THREADS = 96;

    private final List<Tester.Result> all = new ArrayList<>();
    private final List<Tester.Result> shown = new ArrayList<>();
    private ArrayAdapter<Tester.Result> adapter;
    private ExecutorService pool;
    private TextView status;
    private Button scan;
    private Button retest;
    private CheckBox telegramOnly;
    private int run;
    private int done;
    private int total;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setPadding(32, 32, 32, 32);

        scan = button(root, "جستجوی جدید");
        retest = button(root, "تست دوباره‌ی ذخیره‌شده‌ها");
        Button stop = button(root, "توقف");
        Button copyAll = button(root, "کپی ۲۰ پروکسی برتر");
        telegramOnly = new CheckBox(this);
        telegramOnly.setText("فقط مناسب تلگرام");
        root.addView(telegramOnly);
        status = new TextView(this);
        status.setText("لمس: باز کردن در تلگرام (SOCKS5)  |  نگه داشتن: کپی");
        root.addView(status);
        ListView list = new ListView(this);
        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, shown);
        list.setAdapter(adapter);
        root.addView(list);
        setContentView(root);

        scan.setOnClickListener(v -> start(false));
        retest.setOnClickListener(v -> start(true));
        stop.setOnClickListener(v -> stop());
        copyAll.setOnClickListener(v -> copyTop());
        telegramOnly.setOnCheckedChangeListener((v, on) -> refresh());
        list.setOnItemClickListener((p, v, pos, id) -> open(shown.get(pos)));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            copy(shown.get(pos).address());
            return true;
        });
    }

    private Button button(LinearLayout root, String text) {
        Button b = new Button(this);
        b.setText(text);
        root.addView(b);
        return b;
    }

    private void start(boolean savedOnly) {
        final int current = ++run;
        setBusy(true);
        all.clear();
        refresh();
        status.setText("در حال آماده‌سازی...");
        final Set<String> saved = new LinkedHashSet<>(
                getPreferences(MODE_PRIVATE).getStringSet("good", Collections.emptySet()));
        new Thread(() -> {
            // هر مورد: "نوع|ip|port". ذخیره‌شده‌ها اول تست می‌شوند.
            Set<String> items = new LinkedHashSet<>(saved);
            if (!savedOnly) {
                List<String> fresh = new ArrayList<>(download());
                Collections.shuffle(fresh);
                items.addAll(fresh);
            }
            runOnUiThread(() -> test(current, new ArrayList<>(items)));
        }).start();
    }

    private void test(int current, List<String> items) {
        if (current != run) return;
        total = Math.min(items.size(), MAX_TESTS);
        done = 0;
        if (total == 0) {
            status.setText("چیزی برای تست نیست. اینترنت را بررسی کنید.");
            setBusy(false);
            return;
        }
        pool = Executors.newFixedThreadPool(THREADS);
        for (String item : items.subList(0, total)) {
            pool.execute(() -> {
                String[] p = item.split("\\|");
                Tester.Result r = Tester.test(p[0].equals("socks"), p[1], Integer.parseInt(p[2]));
                runOnUiThread(() -> finishOne(current, r));
            });
        }
        pool.shutdown();
    }

    private void finishOne(int current, Tester.Result r) {
        if (current != run) return;
        done++;
        if (r != null) {
            all.add(r);
            all.sort((a, b) -> Long.compare(a.ms, b.ms));
            refresh();
        }
        status.setText("تست " + done + " از " + total + "  |  سالم: " + all.size());
        if (done == total) {
            save();
            setBusy(false);
        }
    }

    private void stop() {
        run++;
        if (pool != null) pool.shutdownNow();
        save();
        setBusy(false);
        status.setText("متوقف شد  |  سالم: " + all.size());
    }

    private void save() {
        if (all.isEmpty()) return;
        Set<String> good = new LinkedHashSet<>();
        for (Tester.Result r : all.subList(0, Math.min(all.size(), 200))) {
            good.add((r.socks ? "socks" : "http") + "|" + r.host + "|" + r.port);
        }
        getPreferences(MODE_PRIVATE).edit().putStringSet("good", good).apply();
    }

    private Set<String> download() {
        Set<String> out = new LinkedHashSet<>();
        for (String[] s : SOURCES) {
            String[] urls = {
                CDN + s[0] + "@" + s[1] + "/" + s[2],
                RAW + s[0] + "/" + s[1] + "/" + s[2]
            };
            // آدرس دوم فقط وقتی امتحان می‌شود که اولی جواب ندهد.
            for (String url : urls) {
                if (read(url, s[3], out)) break;
            }
        }
        return out;
    }

    private boolean read(String url, String type, Set<String> out) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            try (BufferedReader in = new BufferedReader(
                    new InputStreamReader(c.getInputStream()))) {
                String line;
                while ((line = in.readLine()) != null) {
                    Matcher m = ADDRESS.matcher(line.trim());
                    if (!m.find()) continue;
                    int port = Integer.parseInt(m.group(2));
                    if (port > 0 && port <= 65535) {
                        out.add(type + "|" + m.group(1) + "|" + port);
                    }
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void setBusy(boolean busy) {
        scan.setEnabled(!busy);
        retest.setEnabled(!busy);
    }

    private void refresh() {
        shown.clear();
        for (Tester.Result r : all) {
            if (!telegramOnly.isChecked() || r.telegram) shown.add(r);
        }
        adapter.notifyDataSetChanged();
    }

    private void open(Tester.Result r) {
        if (r.socks) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("tg://socks?server=" + r.host + "&port=" + r.port)));
                return;
            } catch (Exception ignored) {
                // تلگرام نصب نیست.
            }
        }
        copy(r.address());
    }

    private void copyTop() {
        StringBuilder b = new StringBuilder();
        for (Tester.Result r : shown.subList(0, Math.min(shown.size(), 20))) {
            b.append(r.socks ? "socks5://" : "http://").append(r.address()).append('\n');
        }
        if (b.length() > 0) copy(b.toString());
    }

    private void copy(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("proxy", text));
        Toast.makeText(this, "کپی شد", Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onDestroy() {
        run++;
        if (pool != null) pool.shutdownNow();
        super.onDestroy();
    }
}
