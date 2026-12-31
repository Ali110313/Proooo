import com.example.proxyturbo.Mtproto;
import java.net.URL;
import java.util.*;
import java.util.concurrent.*;
import java.io.*;

public class LiveCheck {
    public static void main(String[] args) throws Exception {
        String url = "https://raw.githubusercontent.com/0xRadikal/Free-Telegram-Proxy/main/verified/tg.txt";
        List<Mtproto.Proxy> list = new ArrayList<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(new URL(url).openStream()))) {
            String line;
            while ((line = in.readLine()) != null) {
                Mtproto.Proxy p = Mtproto.parse(line);
                if (p != null) list.add(p);
            }
        }
        Collections.shuffle(list);
        list = list.subList(0, Math.min(60, list.size()));
        ExecutorService pool = Executors.newFixedThreadPool(10);
        Map<Mtproto.Proxy, Future<Long>> results = new LinkedHashMap<>();
        for (Mtproto.Proxy p : list) results.put(p, pool.submit(() -> Mtproto.ping(p)));
        int tls = 0, tlsOk = 0, other = 0, otherOk = 0;
        for (Map.Entry<Mtproto.Proxy, Future<Long>> e : results.entrySet()) {
            boolean ok = e.getValue().get() >= 0;
            if (e.getKey().fakeTls()) { tls++; if (ok) tlsOk++; }
            else { other++; if (ok) otherOk++; }
        }
        pool.shutdown();
        System.out.println("RESULT faketls " + tlsOk + "/" + tls + "  other " + otherOk + "/" + other);
        if (tlsOk + otherOk == 0) System.exit(1);
    }
}
