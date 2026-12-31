package com.example.proxyturbo;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * تست واقعی پروکسی MTProto: دست‌دهی FakeTLS و obfuscated2، سپس ارسال req_pq_multi
 * و دریافت پاسخ دیتاسنتر تلگرام از داخل پروکسی. جاوای خالص.
 */
public final class Mtproto {
    private static final int TIMEOUT = 8000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern PARAM = Pattern.compile("[?&](server|port|secret)=([^&\\s\"<]+)");

    public static final class Proxy {
        public final String server;
        public final int port;
        public final String secret;
        final byte[] key;
        final String domain; // فقط برای FakeTLS

        private Proxy(String server, int port, String secret, byte[] key, String domain) {
            this.server = server;
            this.port = port;
            this.secret = secret;
            this.key = key;
            this.domain = domain;
        }

        public boolean fakeTls() {
            return domain != null;
        }

        public String link() {
            return "tg://proxy?server=" + server + "&port=" + port + "&secret=" + secret;
        }
    }

    /** لینک tg://proxy یا t.me/proxy؛ null اگر معتبر نباشد. */
    public static Proxy parse(String line) {
        if (!line.contains("proxy?")) return null;
        String server = null;
        String secret = null;
        int port = 0;
        try {
            Matcher m = PARAM.matcher(line.replace("&amp;", "&"));
            while (m.find()) {
                if (m.group(1).equals("server")) server = m.group(2);
                else if (m.group(1).equals("secret")) secret = m.group(2);
                else port = Integer.parseInt(m.group(2));
            }
            if (server == null || secret == null || port < 1 || port > 65535) return null;
            byte[] raw = decode(URLDecoder.decode(secret.replace("+", "%2B"), "UTF-8"));
            if (raw.length == 16) return new Proxy(server, port, secret, raw, null);
            if (raw.length == 17 && raw[0] == (byte) 0xdd) {
                return new Proxy(server, port, secret, Arrays.copyOfRange(raw, 1, 17), null);
            }
            if (raw.length > 17 && raw[0] == (byte) 0xee) {
                String domain = new String(raw, 17, raw.length - 17, StandardCharsets.US_ASCII);
                if (domain.length() > 180) return null;
                return new Proxy(server, port, secret, Arrays.copyOfRange(raw, 1, 17), domain);
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] decode(String s) {
        if (s.length() % 2 == 0 && s.matches("[0-9a-fA-F]+")) {
            byte[] out = new byte[s.length() / 2];
            for (int i = 0; i < out.length; i++) {
                out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
            }
            return out;
        }
        return Base64.getDecoder().decode(s.replace('-', '+').replace('_', '/').replace("=", ""));
    }

    /** زمان رفت‌وبرگشت تا تلگرام به میلی‌ثانیه؛ منفی یعنی ناموفق. */
    public static long ping(Proxy p) {
        try (Socket s = new Socket()) {
            long begin = System.currentTimeMillis();
            s.connect(new InetSocketAddress(p.server, p.port), TIMEOUT);
            s.setSoTimeout(TIMEOUT);
            DataInputStream in = new DataInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            if (p.fakeTls()) fakeTlsHandshake(p, in, out);

            byte[] init = new byte[64];
            do {
                RANDOM.nextBytes(init);
            } while (reserved(init));
            Arrays.fill(init, 56, 60, (byte) 0xdd); // padded intermediate
            init[60] = 2; // دیتاسنتر ۲
            init[61] = 0;
            byte[] reversed = new byte[48];
            for (int i = 0; i < 48; i++) reversed[i] = init[55 - i];
            Cipher enc = ctr(Cipher.ENCRYPT_MODE, Arrays.copyOfRange(init, 8, 40), p.key,
                    Arrays.copyOfRange(init, 40, 56));
            Cipher dec = ctr(Cipher.DECRYPT_MODE, Arrays.copyOfRange(reversed, 0, 32), p.key,
                    Arrays.copyOfRange(reversed, 32, 48));
            byte[] header = init.clone();
            System.arraycopy(enc.update(init), 56, header, 56, 8);

            byte[] nonce = new byte[16];
            RANDOM.nextBytes(nonce);
            ByteBuffer msg = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
            msg.putInt(40).putLong(0)
                    .putLong((System.currentTimeMillis() / 1000) << 32)
                    .putInt(20).putInt(0xbe7e8ef1).put(nonce);
            ByteArrayOutputStream first = new ByteArrayOutputStream();
            first.write(header);
            first.write(enc.update(msg.array()));
            send(p, out, first.toByteArray());

            // پاسخ: طول(۴) کلید(۸) شناسه(۸) طول(۴) سازنده(۴) nonce(۱۶)
            byte[] reply = new byte[44];
            int got = 0;
            while (got < reply.length) {
                byte[] chunk;
                if (p.fakeTls()) {
                    chunk = record(in, 0x17);
                    chunk = Arrays.copyOfRange(chunk, 5, chunk.length);
                } else {
                    chunk = new byte[reply.length - got];
                    in.readFully(chunk);
                }
                byte[] plain = dec.update(chunk);
                if (plain == null) continue;
                int n = Math.min(plain.length, reply.length - got);
                System.arraycopy(plain, 0, reply, got, n);
                got += n;
            }
            ByteBuffer r = ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN);
            if (r.getInt(24) != 0x05162463) return -1; // resPQ
            if (!Arrays.equals(Arrays.copyOfRange(reply, 28, 44), nonce)) return -1;
            return System.currentTimeMillis() - begin;
        } catch (Exception e) {
            return -1;
        }
    }

    private static boolean reserved(byte[] b) {
        if (b[0] == (byte) 0xef) return true;
        ByteBuffer x = ByteBuffer.wrap(b);
        int a = x.getInt(0);
        return a == 0x48454144 || a == 0x504f5354 || a == 0x47455420 || a == 0x4f505449
                || a == 0x16030102 || a == 0xdddddddd || a == 0xeeeeeeee || x.getInt(4) == 0;
    }

    private static Cipher ctr(int mode, byte[] seed, byte[] secret, byte[] iv)
            throws GeneralSecurityException {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        sha.update(seed);
        sha.update(secret);
        Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
        c.init(mode, new SecretKeySpec(sha.digest(), "AES"), new IvParameterSpec(iv));
        return c;
    }

    private static void send(Proxy p, OutputStream out, byte[] data) throws IOException {
        if (p.fakeTls()) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            b.write(new byte[]{0x14, 3, 3, 0, 1, 1, 0x17, 3, 3,
                    (byte) (data.length >> 8), (byte) data.length});
            b.write(data);
            data = b.toByteArray();
        }
        out.write(data);
    }

    private static byte[] record(DataInputStream in, int type) throws IOException {
        byte[] head = new byte[5];
        in.readFully(head);
        int len = ((head[3] & 255) << 8) | (head[4] & 255);
        if (head[0] != type || head[1] != 3 || len > 17000) throw new IOException("bad record");
        byte[] all = Arrays.copyOf(head, 5 + len);
        in.readFully(all, 5, len);
        return all;
    }

    private static void fakeTlsHandshake(Proxy p, DataInputStream in, OutputStream out)
            throws IOException, GeneralSecurityException {
        byte[] hello = clientHello(p.domain);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(p.key, "HmacSHA256"));
        byte[] digest = mac.doFinal(hello);
        int time = (int) (System.currentTimeMillis() / 1000);
        for (int i = 0; i < 4; i++) digest[28 + i] ^= (byte) (time >> (8 * i));
        System.arraycopy(digest, 0, hello, 11, 32);
        out.write(hello);

        ByteArrayOutputStream reply = new ByteArrayOutputStream();
        reply.write(record(in, 0x16));
        reply.write(record(in, 0x14));
        reply.write(record(in, 0x17));
        byte[] all = reply.toByteArray();
        byte[] theirs = Arrays.copyOfRange(all, 11, 43);
        Arrays.fill(all, 11, 43, (byte) 0);
        mac.update(digest);
        if (!MessageDigest.isEqual(mac.doFinal(all), theirs)) throw new IOException("bad digest");
    }

    /** ClientHello شبیه مرورگر، ۵۱۷ بایت، با فیلد random صفر. */
    private static byte[] clientHello(String domain) throws IOException {
        byte[] host = domain.getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream ext = new ByteArrayOutputStream();
        ByteArrayOutputStream sni = new ByteArrayOutputStream();
        u16(sni, host.length + 3);
        sni.write(0);
        u16(sni, host.length);
        sni.write(host);
        extension(ext, 0x0000, sni.toByteArray());
        extension(ext, 0x0017, new byte[0]);
        extension(ext, 0xff01, new byte[]{0});
        extension(ext, 0x000a, new byte[]{0, 6, 0, 29, 0, 23, 0, 24});
        extension(ext, 0x000b, new byte[]{1, 0});
        extension(ext, 0x0010, new byte[]{0, 12, 2, 'h', '2', 8, 'h', 't', 't', 'p', '/', '1', '.', '1'});
        extension(ext, 0x000d, new byte[]{0, 8, 4, 3, 8, 4, 4, 1, 5, 1});
        byte[] share = new byte[38];
        byte[] pub = new byte[32];
        RANDOM.nextBytes(pub);
        share[1] = 36;
        share[3] = 29;
        share[5] = 32;
        System.arraycopy(pub, 0, share, 6, 32);
        extension(ext, 0x0033, share);
        extension(ext, 0x002d, new byte[]{1, 1});
        extension(ext, 0x002b, new byte[]{4, 3, 4, 3, 3});

        byte[] session = new byte[32];
        RANDOM.nextBytes(session);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        u16(body, 0x0303);
        body.write(new byte[32]);
        body.write(32);
        body.write(session);
        byte[] suites = {0x13, 1, 0x13, 2, 0x13, 3, (byte) 0xc0, 0x2b, (byte) 0xc0, 0x2f,
                (byte) 0xc0, 0x2c, (byte) 0xc0, 0x30, (byte) 0xcc, (byte) 0xa9};
        u16(body, suites.length);
        body.write(suites);
        body.write(1);
        body.write(0);
        // 517 = 5 (record) + 4 (handshake) + body + 2 (طول) + extensions
        int padding = 517 - 5 - 4 - body.size() - 2 - ext.size() - 4;
        if (padding >= 0) extension(ext, 0x0015, new byte[padding]);
        u16(body, ext.size());
        body.write(ext.toByteArray());

        ByteArrayOutputStream all = new ByteArrayOutputStream();
        all.write(new byte[]{0x16, 3, 1});
        u16(all, body.size() + 4);
        all.write(1);
        all.write(0);
        u16(all, body.size());
        all.write(body.toByteArray());
        return all.toByteArray();
    }

    private static void u16(ByteArrayOutputStream o, int v) {
        o.write(v >> 8);
        o.write(v);
    }

    private static void extension(ByteArrayOutputStream o, int type, byte[] data) throws IOException {
        u16(o, type);
        u16(o, data.length);
        o.write(data);
    }
}
