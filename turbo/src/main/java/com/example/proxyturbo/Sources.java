package com.example.proxyturbo;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;

final class Sources {
    private static final String RADIKAL = "https://raw.githubusercontent.com/0xRadikal/Free-Telegram-Proxy/main/";
    private static final String MIRROR = "https://cdn.jsdelivr.net/gh/0xRadikal/Free-Telegram-Proxy@main/";
    // هر گروه: آدرس‌های جایگزین یک لیست
    private static final String[][] LISTS = {
        {RADIKAL + "countries/IR.txt", MIRROR + "countries/IR.txt"},
        {RADIKAL + "faketls/tg.txt", MIRROR + "faketls/tg.txt"},
        {RADIKAL + "verified/tg.txt", MIRROR + "verified/tg.txt"},
        {"https://zakky8.github.io/mtproto-proxy-pro/censorship_resistant.txt"},
        {"https://zakky8.github.io/mtproto-proxy-pro/by_country/IR.txt"},
        {"https://raw.githubusercontent.com/SoliSpirit/mtproto/master/all_proxies.txt",
         "https://cdn.jsdelivr.net/gh/SoliSpirit/mtproto@master/all_proxies.txt"},
    };

    /** خط‌های لینک پروکسی از همه‌ی منابعی که در دسترس‌اند. */
    static Set<String> download() {
        Set<String> out = new LinkedHashSet<>();
        for (String[] mirrors : LISTS) {
            for (String url : mirrors) {
                if (read(url, out)) break;
            }
        }
        return out;
    }

    private static boolean read(String url, Set<String> out) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            try (BufferedReader in = new BufferedReader(
                    new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                int count = 0;
                while ((line = in.readLine()) != null && count < 1500) {
                    if (line.contains("proxy?")) {
                        out.add(line.trim());
                        count++;
                    }
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
