package com.example.proxyturbo;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class MainActivity extends Activity {
    private static final int MAX_TESTS = 900;
    private static final int WATCHED = 30;

    /** فقط روی نخ رابط کاربری تغییر می‌کند. */
    private static final class Item {
        final Mtproto.Proxy proxy;
        long ms;
        int checks = 1;
        int passed = 1;
        boolean alive = true;

        Item(Mtproto.Proxy proxy, long ms) {
            this.proxy = proxy;
            this.ms = ms;
        }

        double score() {
            double ratio = (double) passed / checks;
            double bonus = proxy.fakeTls() ? 1.3 : 1;
            return (alive ? 1 : 0.01) * Math.pow(ratio, 4) * bonus * Math.min(checks, 5)
                    / (500.0 + ms);
        }

        @Override public String toString() {
            return (alive ? "🟢 " : "🔴 ") + proxy.server + ":" + proxy.port
                    + "\n" + ms + " ms  |  موفق " + passed + " از " + checks
                    + (proxy.fakeTls() ? "  |  FakeTLS" : "");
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
        find.setText("پیدا کردن پروکسی تلگرام");
        Button stop = new Button(this);
        stop.setText("توقف");
        status = new TextView(this);
        status.setText("اول VPN را خاموش کنید. لمس: اتصال در تلگرام  |  نگه داشتن: کپی لینک");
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
        list.setOnItemClickListener((p, v, pos, id) -> open(items.get(pos).proxy));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            copy(items.get(pos).proxy.link());
            return true;
        });
    }

    private boolean vpnActive() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkCapabilities n = cm.getNetworkCapabilities(cm.getActiveNetwork());
        return n != null && n.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
    }

    private void start() {
        if (vpnActive()) {
            status.setText("VPN روشن است و نتیجه را غلط می‌کند. خاموشش کنید و دوباره بزنید.");
            return;
        }
        stopWork();
        final int current = run;
        find.setEnabled(false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        items.clear();
        adapter.notifyDataSetChanged();
        status.setText("در حال دریافت لیست‌ها...");
        worker = new Thread(() -> {
            try {
                work(current);
            } catch (InterruptedException ignored) {
                // توقف
            }
        });
        worker.start();
    }

    private void work(int current) throws InterruptedException {
        Set<String> saved = getPreferences(MODE_PRIVATE).getStringSet("good", Collections.emptySet());
        Set<String> cache = getPreferences(MODE_PRIVATE).getStringSet("cache", Collections.emptySet());
        Set<String> fresh = Sources.download();
        if (!fresh.isEmpty()) {
            getPreferences(MODE_PRIVATE).edit().putStringSet("cache", fresh).apply();
        }
        List<String> rest = new ArrayList<>(fresh.isEmpty() ? cache : fresh);
        Collections.shuffle(rest);
        Set<String> lines = new LinkedHashSet<>(saved);
        lines.addAll(rest);

        Map<String, Mtproto.Proxy> unique = new LinkedHashMap<>();
        for (String line : lines) {
            Mtproto.Proxy p = Mtproto.parse(line);
            if (p != null) unique.putIfAbsent(p.server + ":" + p.port + ":" + p.secret, p);
            if (unique.size() >= MAX_TESTS) break;
        }
        if (unique.isEmpty()) {
            runOnUiThread(() -> {
                if (current == run) idle("لیستی دریافت نشد. یک بار با VPN اپ را باز کنید و دوباره بدون VPN امتحان کنید.");
            });
            return;
        }

        AtomicInteger count = new AtomicInteger();
        List<Callable<Void>> jobs = new ArrayList<>();
        for (Mtproto.Proxy p : unique.values()) {
            jobs.add(() -> {
                long ms = Mtproto.ping(p);
                int n = count.incrementAndGet();
                runOnUiThread(() -> {
                    if (current != run) return;
                    if (ms >= 0) {
                        items.add(new Item(p, ms));
                        sort();
                    }
                    status.setText("تست " + n + " از " + unique.size() + "  |  وصل: " + items.size());
                });
                return null;
            });
        }
        parallel(40, jobs);

        for (int round = 1; current == run; round++) {
            Thread.sleep(20_000);
            List<Item> best = new ArrayList<>();
            java.util.concurrent.FutureTask<Void> pick = new java.util.concurrent.FutureTask<>(() -> {
                best.addAll(items.subList(0, Math.min(items.size(), WATCHED)));
                return null;
            });
            runOnUiThread(pick);
            try {
                pick.get();
            } catch (java.util.concurrent.ExecutionException e) {
                throw new IllegalStateException(e);
            }
            if (best.isEmpty()) {
                runOnUiThread(() -> {
                    if (current == run) idle("هیچ پروکسی‌ای جواب نداد. شبکه‌ی دیگری (وای‌فای/دیتا) را امتحان کنید.");
                });
                return;
            }
            final int r = round;
            runOnUiThread(() -> {
                if (current == run) status.setText("پایش پایداری، دور " + r + "  (چند دقیقه صبر کنید)");
            });
            jobs.clear();
            for (Item item : best) {
                jobs.add(() -> {
                    long ms = Mtproto.ping(item.proxy);
                    runOnUiThread(() -> {
                        if (current != run) return;
                        item.checks++;
                        item.alive = ms >= 0;
                        if (ms >= 0) {
                            item.passed++;
                            item.ms = (item.ms * 2 + ms) / 3;
                        }
                        sort();
                        save();
                    });
                    return null;
                });
            }
            parallel(6, jobs);
        }
    }

    private void parallel(int threads, List<Callable<Void>> jobs) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            pool.invokeAll(jobs);
        } finally {
            pool.shutdownNow();
        }
    }

    private void sort() {
        items.sort((a, b) -> Double.compare(b.score(), a.score()));
        adapter.notifyDataSetChanged();
    }

    private void save() {
        Set<String> good = new LinkedHashSet<>();
        for (Item i : items) {
            if (i.checks >= 3 && i.alive && i.passed == i.checks) good.add(i.proxy.link());
        }
        if (!good.isEmpty()) {
            getPreferences(MODE_PRIVATE).edit().putStringSet("good", good).apply();
        }
    }

    private void stopWork() {
        run++;
        if (worker != null) worker.interrupt();
    }

    private void idle(String text) {
        status.setText(text);
        find.setEnabled(true);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void open(Mtproto.Proxy p) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(p.link())));
        } catch (Exception e) {
            copy(p.link());
        }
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
