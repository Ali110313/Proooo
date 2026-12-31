import com.example.proxyturbo.Tester;
import java.io.*;
import java.net.URL;
import java.util.*;
import java.util.concurrent.*;

public class LiveCheck {
    public static void main(String[] args) throws Exception {
        check("http", false);
        check("socks5", true);
    }

    static void check(String kind, boolean socks) throws Exception {
        List<String> list = new ArrayList<>();
        URL url = new URL("https://raw.githubusercontent.com/monosans/proxy-list/main/proxies/" + kind + ".txt");
        try (BufferedReader in = new BufferedReader(new InputStreamReader(url.openStream()))) {
            String line;
            while ((line = in.readLine()) != null) if (line.matches("[0-9.]+:[0-9]+")) list.add(line);
        }
        Collections.shuffle(list);
        ExecutorService pool = Executors.newFixedThreadPool(20);
        List<Future<Boolean>> results = new ArrayList<>();
        for (String a : list.subList(0, Math.min(100, list.size()))) {
            String[] p = a.split(":");
            results.add(pool.submit(() -> Tester.test(socks, p[0], Integer.parseInt(p[1])) != null));
        }
        int ok = 0;
        for (Future<Boolean> f : results) if (f.get()) ok++;
        pool.shutdown();
        System.out.println("RESULT " + kind + " " + ok + "/" + results.size());
    }
}
