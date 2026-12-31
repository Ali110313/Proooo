package com.example.proxyturbo;

/** سابقه‌ی یک پروکسی. فقط از نخ رابط کاربری تغییر می‌کند. */
final class Candidate {
    final Tester.Result info;
    int lastSpeed;
    private int slowest;
    private int checks;
    private int passed;
    private boolean alive;

    Candidate(Tester.Result info) {
        this.info = info;
    }

    /** kbps: صفر = شکست، منفی = وصل شد ولی سرعت سنجیده نشد. */
    void record(int kbps) {
        checks++;
        alive = kbps != 0;
        if (alive) passed++;
        if (kbps > 0) {
            lastSpeed = kbps;
            slowest = slowest == 0 ? kbps : Math.min(slowest, kbps);
        }
    }

    boolean stable() {
        return alive && passed * 10 >= checks * 8;
    }

    /** کمترین سرعت دیده‌شده، با جریمه‌ی سنگین برای قطعی. */
    double score() {
        double ratio = (passed + 1.0) / (checks + 2.0);
        return slowest * Math.pow(ratio, 4) * (alive ? 1 : 0.05);
    }

    String key() {
        return (info.socks ? "socks" : "http") + "|" + info.host + "|" + info.port;
    }

    @Override public String toString() {
        return (alive ? "🟢 " : "🔴 ") + (info.socks ? "SOCKS5  " : "HTTP  ") + info.address()
                + "\nکمترین سرعت " + slowest + " KB/s  |  موفق " + passed + " از " + checks
                + (info.telegram ? "  |  تلگرام ✓" : "");
    }
}
