package com.example.proxyturbo;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.WindowManager;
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
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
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

    private static final int SPEED_TESTS = 45;
    private static final int WATCHED = 10;
    private static final long PAUSE_MS = 15_000;

    private final List<Candidate> all = new ArrayList<>();
    private final List<Candidate> shown = new ArrayList<>();
    private ArrayAdapter<Candidate> adapter;
    private Thread worker;
    private TextView status;
    private Button scan;
    private Button retest;
    private CheckBox telegramOnly;
    private volatile int run;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setPadding(32, 32, 32, 32);

        scan = button(root, "جستجوی جدید");
        retest = button(root, "تست دوباره‌ی پایدارها");
        Button stop = button(root, "توقف");
        Button copyAll = button(root, "کپی ۵ پروکسی برتر");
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
            copy(shown.get(pos).info.address());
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
        stopWork();
        final int current = run;
        setBusy(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        all.clear();
        refresh();
        status.setText("در حال دریافت لیست...");
        final Set<String> saved = new LinkedHashSet<>(
                getPreferences(MODE_PRIVATE).getStringSet("good", Collections.emptySet()));
        worker = new Thread(() -> {
            try {
                pipeline(current, saved, savedOnly);
            } catch (InterruptedException ignored) {
                // کاربر توقف را زده است.
            }
        });
        worker.start();
    }

    /** مرحله ۱: اتصال. مرحله ۲: سرعت. مرحله ۳: پایش مداوم دوام. */
    private void pipeline(int current, Set<String> saved, boolean savedOnly)
            throws InterruptedException {
        Set<String> items = new LinkedHashSet<>(saved);
        if (!savedOnly) {
            List<String> fresh = new ArrayList<>(download());
            Collections.shuffle(fresh);
            items.addAll(fresh);
        }
        List<String> batch = new ArrayList<>(items);
        batch = batch.subList(0, Math.min(batch.size(), MAX_TESTS));

        List<Candidate> alive = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger count = new AtomicInteger();
        final int size = batch.size();
        List<Callable<Void>> jobs = new ArrayList<>();
        for (String item : batch) {
            jobs.add(() -> {
                String[] p = item.split("\\|");
                Tester.Result r = Tester.test(p[0].equals("socks"), p[1], Integer.parseInt(p[2]));
                if (r != null) alive.add(new Candidate(r));
                int n = count.incrementAndGet();
                if (n % 20 == 0 || n == size) {
                    say(current, "مرحله ۱ از ۳: اتصال " + n + "/" + size + "  |  وصل: " + alive.size());
                }
                return null;
            });
        }
        parallel(THREADS, jobs);
        if (alive.isEmpty()) {
            finish(current, "پروکسی سالمی پیدا نشد. اینترنت را بررسی و دوباره امتحان کنید.");
            return;
        }

        // ذخیره‌شده‌ها و کم‌تأخیرها اول تست سرعت می‌شوند.
        List<Candidate> fast = new ArrayList<>(alive);
        fast.sort((x, y) -> {
            boolean a = saved.contains(x.key());
            boolean b = saved.contains(y.key());
            return a != b ? (a ? -1 : 1) : Long.compare(x.info.ms, y.info.ms);
        });
        fast = new ArrayList<>(fast.subList(0, Math.min(fast.size(), SPEED_TESTS)));
        AtomicInteger measured = new AtomicInteger();
        final int speedTotal = fast.size();
        jobs.clear();
        for (Candidate c : fast) {
            jobs.add(() -> {
                int kbps = Tester.speed(c.info.socks, c.info.host, c.info.port);
                int n = measured.incrementAndGet();
                runOnUiThread(() -> {
                    if (current != run) return;
                    if (kbps > 0) {
                        c.record(kbps);
                        all.add(c);
                        refresh();
                    }
                    status.setText("مرحله ۲ از ۳: سرعت " + n + "/" + speedTotal);
                });
                return null;
            });
        }
        // تعداد کم، تا تست‌ها پهنای باند هم را نگیرند.
        parallel(3, jobs);

        List<Candidate> best = new ArrayList<>(fast);
        best.removeIf(c -> c.lastSpeed == 0);
        best.sort((x, y) -> Integer.compare(y.lastSpeed, x.lastSpeed));
        best = new ArrayList<>(best.subList(0, Math.min(best.size(), WATCHED)));
        if (best.isEmpty()) {
            finish(current, "هیچ‌کدام از تست سرعت رد نشدند. دوباره جستجو کنید.");
            return;
        }

        // تا وقتی کاربر توقف نزند، بهترین‌ها دوباره سنجیده می‌شوند.
        for (int round = 1; current == run; round++) {
            Thread.sleep(PAUSE_MS);
            say(current, "مرحله ۳ از ۳: پایش دوام، دور " + round
                    + "  (هرچه بیشتر بماند، نتیجه دقیق‌تر است)");
            for (Candidate c : best) {
                // هر دور اتصال؛ هر سه دور یک بار سرعت هم.
                int kbps;
                if (round % 3 == 0) {
                    kbps = Tester.speed(c.info.socks, c.info.host, c.info.port);
                } else {
                    Tester.Result r = Tester.test(c.info.socks, c.info.host, c.info.port);
                    kbps = r == null ? 0 : -1;
                }
                if (Thread.currentThread().isInterrupted()) return;
                runOnUiThread(() -> {
                    if (current != run) return;
                    c.record(kbps);
                    refresh();
                    save();
                });
            }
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

    private void say(int current, String text) {
        runOnUiThread(() -> {
            if (current == run) status.setText(text);
        });
    }

    private void finish(int current, String text) {
        runOnUiThread(() -> {
            if (current != run) return;
            status.setText(text);
            setBusy(false);
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
    }

    private void stopWork() {
        run++;
        if (worker != null) worker.interrupt();
    }

    private void stop() {
        stopWork();
        save();
        setBusy(false);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        status.setText("متوقف شد");
    }

    private void save() {
        Set<String> good = new LinkedHashSet<>();
        for (Candidate c : all) {
            if (c.stable()) good.add(c.key());
        }
        if (!good.isEmpty()) {
            getPreferences(MODE_PRIVATE).edit().putStringSet("good", good).apply();
        }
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
        all.sort((x, y) -> Double.compare(y.score(), x.score()));
        shown.clear();
        for (Candidate c : all) {
            if (!telegramOnly.isChecked() || c.info.telegram) shown.add(c);
        }
        adapter.notifyDataSetChanged();
    }

    private void open(Candidate c) {
        if (c.info.socks) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("tg://socks?server=" + c.info.host + "&port=" + c.info.port)));
                return;
            } catch (Exception ignored) {
                // تلگرام نصب نیست.
            }
        }
        copy(c.info.address());
    }

    private void copyTop() {
        StringBuilder b = new StringBuilder();
        for (Candidate c : shown.subList(0, Math.min(shown.size(), 5))) {
            b.append(c.info.socks ? "socks5://" : "http://").append(c.info.address()).append('\n');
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
        stopWork();
        super.onDestroy();
    }
}
