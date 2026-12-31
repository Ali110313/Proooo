package com.example.proxyturbo;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** تست واقعی پروکسی. به کلاس‌های اندروید وابسته نیست. */
public final class Tester {
    private static final int TIMEOUT = 7000;
    private static final String WEB_HOST = "www.gstatic.com";
    private static final String TELEGRAM_IP = "149.154.167.51";

    public static final class Result {
        public final boolean socks;
        public final String host;
        public final int port;
        public final long ms;
        public final boolean telegram;

        public Result(boolean socks, String host, int port, long ms, boolean telegram) {
            this.socks = socks;
            this.host = host;
            this.port = port;
            this.ms = ms;
            this.telegram = telegram;
        }

        public String address() {
            return host + ":" + port;
        }

        @Override public String toString() {
            return (socks ? "SOCKS5  " : "HTTP  ") + address() + "\n" + ms + " ms"
                    + (telegram ? "  |  تلگرام ✓" : "");
        }
    }

    /** null یعنی پروکسی کار نمی‌کند. */
    public static Result test(boolean socks, String host, int port) {
        long begin = System.currentTimeMillis();
        try (Socket tunnel = open(socks, host, port, WEB_HOST, 443)) {
            SSLSocket tls = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(tunnel, WEB_HOST, 443, true);
            SSLParameters params = tls.getSSLParameters();
            // گواهی باید مال همین دامنه باشد تا پروکسی دستکاری‌کننده رد شود.
            params.setEndpointIdentificationAlgorithm("HTTPS");
            tls.setSSLParameters(params);
            tls.getOutputStream().write(("GET /generate_204 HTTP/1.1\r\nHost: " + WEB_HOST
                    + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            if (!readLine(tls.getInputStream()).contains(" 204")) return null;
        } catch (Exception e) {
            return null;
        }
        long ms = System.currentTimeMillis() - begin;

        boolean telegram = false;
        if (socks) {
            try (Socket ignored = open(true, host, port, TELEGRAM_IP, 443)) {
                telegram = true;
            } catch (Exception ignored) {
                // وب کار می‌کند ولی تلگرام نه.
            }
        }
        return new Result(socks, host, port, ms, telegram);
    }

    private static final String SPEED_HOST = "speed.cloudflare.com";
    private static final int SPEED_BYTES = 1_500_000;
    private static final long SPEED_LIMIT_MS = 10_000;

    /** سرعت پایدار به KB/s؛ صفر یعنی ناموفق. */
    public static int speed(boolean socks, String host, int port) {
        try (Socket tunnel = open(socks, host, port, SPEED_HOST, 443)) {
            SSLSocket tls = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(tunnel, SPEED_HOST, 443, true);
            SSLParameters params = tls.getSSLParameters();
            params.setEndpointIdentificationAlgorithm("HTTPS");
            tls.setSSLParameters(params);
            tls.getOutputStream().write(("GET /__down?bytes=" + SPEED_BYTES + " HTTP/1.1\r\nHost: "
                    + SPEED_HOST + "\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            InputStream in = tls.getInputStream();
            if (!readLine(in).contains(" 200")) return 0;
            while (!readLine(in).isEmpty()) {
                // رد کردن هدرها
            }
            return measure(in, SPEED_BYTES, SPEED_LIMIT_MS);
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * سرعت نیمه‌ی اول و دوم جدا حساب می‌شود و کمترین برمی‌گردد،
     * تا پروکسی‌ای که اول تند است و بعد کند می‌شود امتیاز بالا نگیرد.
     * اگر در مهلت تعیین‌شده تمام نشود، سرعت دو نیمه‌ی زمان مقایسه می‌شود.
     */
    static int measure(InputStream in, int size, long limitMs) {
        byte[] buf = new byte[8192];
        long start = System.nanoTime();
        long limit = limitMs * 1_000_000;
        long halfBytesAt = 0;
        int got = 0;
        int atHalfTime = -1;
        try {
            while (got < size) {
                long t = System.nanoTime() - start;
                if (t >= limit) break;
                if (atHalfTime < 0 && t >= limit / 2) atHalfTime = got;
                int n = in.read(buf);
                if (n < 0) break;
                got += n;
                if (halfBytesAt == 0 && got >= size / 2) halfBytesAt = System.nanoTime() - start;
            }
        } catch (IOException e) {
            // توقف وسط دانلود: پایین‌تر به عنوان شکست حساب می‌شود.
        }
        long end = Math.max(1, System.nanoTime() - start);
        double first;
        double second;
        if (got >= size) {
            first = (size / 2.0) / Math.max(1, halfBytesAt);
            second = (size / 2.0) / Math.max(1, end - halfBytesAt);
        } else if (end >= limit && atHalfTime >= 0) {
            first = atHalfTime / (limit / 2.0);
            second = (got - atHalfTime) / (end - limit / 2.0);
        } else {
            return 0; // اتصال قبل از پایان قطع شد
        }
        return (int) (Math.min(first, second) * 1_000_000_000 / 1024);
    }

    static Socket open(boolean socks, String host, int port, String target, int targetPort)
            throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), TIMEOUT);
            s.setSoTimeout(TIMEOUT);
            if (socks) socks5(s, target, targetPort);
            else httpConnect(s, target, targetPort);
            return s;
        } catch (IOException e) {
            s.close();
            throw e;
        }
    }

    /** نام دامنه را خود پروکسی resolve می‌کند تا DNS دستکاری‌شده اثری نداشته باشد. */
    private static void socks5(Socket s, String target, int port) throws IOException {
        OutputStream out = s.getOutputStream();
        DataInputStream in = new DataInputStream(s.getInputStream());
        out.write(new byte[]{5, 1, 0});
        if (in.readByte() != 5 || in.readByte() != 0) throw new IOException("auth");

        byte[] name = target.getBytes(StandardCharsets.US_ASCII);
        byte[] req = new byte[7 + name.length];
        req[0] = 5;
        req[1] = 1;
        req[3] = 3;
        req[4] = (byte) name.length;
        System.arraycopy(name, 0, req, 5, name.length);
        req[5 + name.length] = (byte) (port >> 8);
        req[6 + name.length] = (byte) port;
        out.write(req);

        byte[] head = new byte[4];
        in.readFully(head);
        if (head[0] != 5 || head[1] != 0) throw new IOException("refused");
        int rest;
        if (head[3] == 1) rest = 4;
        else if (head[3] == 4) rest = 16;
        else if (head[3] == 3) rest = in.readUnsignedByte();
        else throw new IOException("bad reply");
        in.readFully(new byte[rest + 2]);
    }

    private static void httpConnect(Socket s, String target, int port) throws IOException {
        String hostPort = target + ":" + port;
        s.getOutputStream().write(("CONNECT " + hostPort + " HTTP/1.1\r\nHost: " + hostPort
                + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        InputStream in = s.getInputStream();
        String status = readLine(in);
        if (!status.startsWith("HTTP/") || !status.contains(" 200")) {
            throw new IOException("refused");
        }
        for (int i = 0; i < 100; i++) {
            if (readLine(in).isEmpty()) return;
        }
        throw new IOException("headers too long");
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        int c;
        while ((c = in.read()) != '\n') {
            if (c < 0 || b.length() > 4096) throw new IOException("closed");
            if (c != '\r') b.append((char) c);
        }
        return b.toString();
    }
}
