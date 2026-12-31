package com.example.proxyturbo;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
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

/** پروکسی HTTP و SOCKS5؛ HTTP برای «پروکسی بالادست» سایفون. */
public class MainActivity extends Activity {
    private static final String CDN = "https://cdn.jsdelivr.net/gh/";
    private static final String RAW = "https://raw.githubusercontent.com/";
    private static final String[][] SOURCES = {
        {"TheSpeedX/PROXY-List", "master", "http.txt", "http"},
        {"monosans/proxy-list", "main", "proxies/http.txt", "http"},
        {"proxifly/free-proxy-list", "main", "proxies/protocols/http/data.txt", "http"},
        {"TheSpeedX/PROXY-List", "master", "socks5.txt", "socks5"},
        {"monosans/proxy-list", "main", "proxies/socks5.txt", "socks5"},
        {"hookzof/socks5_list", "master", "proxy.txt", "socks5"},
    };
    private static final Pattern ADDRESS =
            Pattern.compile("^(?:(?:http|socks5)://)?((?:\\d{1,3}\\.){3}\\d{1,3}):(\\d{1,5})");
    private static final int MAX_TESTS = 3000;

    private static final class Item {
        final Tester.Result info;
        int checks = 1;
        int passed = 1;
        boolean alive = true;

        Item(Tester.Result info) {
            this.info = info;
        }

        double score() {
            double ratio = (double) passed / checks;
            return (alive ? 1 : 0.01) * Math.pow(ratio, 4) * Math.min(checks, 5) / (500.0 + info.ms);
        }

        @Override public String toString() {
            return (alive ? "🟢 " : "🔴 ") + (info.socks ? "SOCKS5  " : "HTTP  ") + info.address() + "\n" + info.ms
                    + " ms  |  موفق " + passed + " از " + checks;
        }
    }

    private final List<Item> items = new ArrayList<>();
    private ArrayAdapter<Item> adapter;
    private TextView status;
    private Button find;
    private Thread worker;
    private volatile int run;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setPadding(32, 32, 32, 32);
        find = new Button(this);
        find.setText("پیدا کردن پروکسی برای سایفون");
        Button stop = new Button(this);
        stop.setText("توقف");
        status = new TextView(this);
        status.setText("اول سایفون و هر VPN را قطع کنید. برای استفاده، یک پروکسی را لمس کنید.");
        ListView list = new ListView(this);
        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, items);
        list.setAdapter(adapter);
        root.addView(find);
        root.addView(stop);
        root.addView(status);
        root.addView(list);
        setContentView(root);

        find.setOnClickListener(v -> start());
        stop.setOnClickListener(v -> {
            stopWork();
            idle("متوقف شد");
        });
        list.setOnItemClickListener((p, v, pos, id) -> use(items.get(pos).info));
    }

    private void use(Tester.Result r) {
        new AlertDialog.Builder(this)
                .setTitle(r.address())
                .setMessage((r.socks
                        ? "این SOCKS5 است. تنظیمات سایفون معمولاً فقط HTTP می‌پذیرد؛ برای اپ‌های دارای تنظیم SOCKS5 استفاده کنید.\n"
                        : "در سایفون: تنظیمات ← Proxy Settings ← اتصال از طریق HTTP proxy.\n")
                        + "Host: " + r.host + "\nPort: " + r.port)
                .setPositiveButton("کپی Host", (d, w) -> copy(r.host))
                .setNegativeButton("کپی Port", (d, w) -> copy(String.valueOf(r.port)))
                .setNeutralButton("باز کردن سایفون", (d, w) -> openPsiphon())
                .show();
    }

    private void openPsiphon() {
        for (String name : new String[]{"com.psiphon3.subscription", "com.psiphon3"}) {
            Intent i = getPackageManager().getLaunchIntentForPackage(name);
            if (i != null) {
                startActivity(i);
                return;
            }
        }
        Toast.makeText(this, "سایفون را دستی باز کنید", Toast.LENGTH_SHORT).show();
    }

    private void start() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkCapabilities n = cm.getNetworkCapabilities(cm.getActiveNetwork());
        if (n != null && n.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
            status.setText("سایفون یا VPN روشن است. قطعش کنید و دوباره بزنید.");
            return;
        }
        stopWork();
        final int current = run;
        find.setEnabled(false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        items.clear();
        adapter.notifyDataSetChanged();
        status.setText("در حال دریافت لیست‌ها...");
        worker = new Thread(() -> work(current));
        worker.start();
    }

    private void work(int current) {
        Set<String> all = new LinkedHashSet<>(
                getPreferences(MODE_PRIVATE).getStringSet("good2", Collections.emptySet()));
        Set<String> cache = getPreferences(MODE_PRIVATE).getStringSet("cache2", Collections.emptySet());
        Set<String> fresh = download();
        if (!fresh.isEmpty()) {
            getPreferences(MODE_PRIVATE).edit().putStringSet("cache2", fresh).apply();
        }
        List<String> rest = new ArrayList<>(fresh.isEmpty() ? cache : fresh);
        Collections.shuffle(rest);
        all.addAll(rest);
        List<String> batch = new ArrayList<>(all);
        batch = batch.subList(0, Math.min(batch.size(), MAX_TESTS));

        ExecutorService pool = Executors.newFixedThreadPool(80);
        final int total = batch.size();
        final int[] done = {0};
        for (String address : batch) {
            pool.execute(() -> {
                if (current != run) return;
                String[] p = address.split("[|:]");
                Tester.Result r = Tester.test(p[0].equals("socks5"), p[1], Integer.parseInt(p[2]));
                runOnUiThread(() -> {
                    if (current != run) return;
                    if (r != null) {
                        items.add(new Item(r));
                        sort();
                    }
                    status.setText("تست " + (++done[0]) + " از " + total + "  |  وصل: " + items.size());
                    if (done[0] == total) watch(current, 1);
                });
            });
        }
        pool.shutdown();
        if (total == 0) {
            runOnUiThread(() -> {
                if (current == run) idle("لیستی دریافت نشد. یک بار با سایفون روشن اپ را ببندید و بعد دوباره امتحان کنید.");
            });
        }
    }

    /** بهترین‌ها را هر ۲۰ ثانیه دوباره تست می‌کند تا ناپایدارها پایین بروند. */
    private void watch(int current, int round) {
        if (items.isEmpty()) {
            idle("هیچ پروکسی‌ای جواب نداد.");
            return;
        }
        status.postDelayed(() -> {
            if (current != run) return;
            status.setText("پایش پایداری، دور " + round);
            List<Item> best = new ArrayList<>(items.subList(0, Math.min(items.size(), 15)));
            new Thread(() -> {
                for (Item item : best) {
                    if (current != run) return;
                    boolean ok = Tester.test(item.info.socks, item.info.host, item.info.port) != null;
                    runOnUiThread(() -> {
                        if (current != run) return;
                        item.checks++;
                        item.alive = ok;
                        if (ok) item.passed++;
                        sort();
                        save();
                    });
                }
                runOnUiThread(() -> {
                    if (current == run) watch(current, round + 1);
                });
            }).start();
        }, 20_000);
    }

    private Set<String> download() {
        Set<String> out = new LinkedHashSet<>();
        for (String[] s : SOURCES) {
            if (!read(CDN + s[0] + "@" + s[1] + "/" + s[2], s[3], out)) {
                read(RAW + s[0] + "/" + s[1] + "/" + s[2], s[3], out);
            }
        }
        return out;
    }

    private boolean read(String url, String type, Set<String> out) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            try (BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream()))) {
                String line;
                while ((line = in.readLine()) != null) {
                    Matcher m = ADDRESS.matcher(line.trim());
                    if (!m.find()) continue;
                    int port = Integer.parseInt(m.group(2));
                    if (port > 0 && port <= 65535) out.add(type + "|" + m.group(1) + ":" + port);
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void sort() {
        items.sort((a, b) -> Double.compare(b.score(), a.score()));
        adapter.notifyDataSetChanged();
    }

    private void save() {
        Set<String> good = new LinkedHashSet<>();
        for (Item i : items) {
            if (i.checks >= 3 && i.alive && i.passed == i.checks) good.add((i.info.socks ? "socks5|" : "http|") + i.info.address());
        }
        if (!good.isEmpty()) {
            getPreferences(MODE_PRIVATE).edit().putStringSet("good2", good).apply();
        }
    }

    private void stopWork() {
        run++;
    }

    private void idle(String text) {
        status.setText(text);
        find.setEnabled(true);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void copy(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("proxy", text));
        Toast.makeText(this, "کپی شد", Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onDestroy() {
        stopWork();
        super.onDestroy();
    }
}
