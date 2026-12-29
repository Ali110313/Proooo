package com.example.proxyfinder

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.CompletionService
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private data class Candidate(val host: String, val port: Int, val kind: String)
private data class WorkingProxy(val candidate: Candidate, val latencyMs: Long)

class MainActivity : Activity() {
    private val scanExecutor = Executors.newSingleThreadExecutor()
    private val testExecutor = Executors.newFixedThreadPool(40)
    private lateinit var status: TextView
    private lateinit var output: TextView
    private lateinit var scanButton: Button
    private var best: WorkingProxy? = null
    private var workingItems: List<WorkingProxy> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 32, 28, 24)
        }
        content.addView(TextView(this).apply {
            text = "Proxy Finder"
            textSize = 26f
            setTypeface(null, Typeface.BOLD)
        })
        content.addView(TextView(this).apply {
            text = "یافتن و آزمایش پراکسی‌های HTTP و SOCKS5"
            textSize = 16f
        })
        scanButton = Button(this).apply {
            text = "پیدا کردن بهترین پراکسی"
            setOnClickListener { startScan() }
        }
        status = TextView(this).apply {
            text = "برای شروع دکمه را بزنید."
            textSize = 15f
        }
        output = TextView(this).apply { textSize = 15f }
        content.addView(scanButton)
        content.addView(status)
        content.addView(output)
        content.addView(Button(this).apply {
            text = "کپی بهترین پراکسی"
            setOnClickListener { copyBest() }
        })
        content.addView(TextView(this).apply {
            text = "کپی گروهی پراکسی‌های سالم (از سریع‌ترین به کندترین):"
            textSize = 14f
        })
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(Button(this@MainActivity).apply {
                text = "۵ تا"
                setOnClickListener { copyTop(5) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(this@MainActivity).apply {
                text = "۱۰ تا"
                setOnClickListener { copyTop(10) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(this@MainActivity).apply {
                text = "۲۰ تا"
                setOnClickListener { copyTop(20) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
        content.addView(Button(this).apply {
            text = "کپی همه پراکسی‌های سالم"
            setOnClickListener { copyTop(Int.MAX_VALUE) }
        })
        content.addView(TextView(this).apply {
            text = "این برنامه تنظیمات Psiphon را خودکار تغییر نمی‌دهد. پراکسی‌های عمومی ممکن است ناامن یا ناپایدار باشند؛ برای حساب‌ها و اطلاعات حساس استفاده نکنید."
            textSize = 13f
        })
        setContentView(ScrollView(this).apply {
            addView(content, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        })
    }

    private fun startScan() {
        scanButton.isEnabled = false
        status.text = "در حال دریافت فهرست پراکسی‌ها..."
        output.text = ""
        best = null
        workingItems = emptyList()

        scanExecutor.execute {
            try {
                // Try previously working endpoints first. This is useful when public
                // proxy-list websites become temporarily unreachable.
                val cached = loadCachedCandidates()
                val fresh = try { fetchCandidates() } catch (_: Exception) { emptyList() }
                val candidates = (cached + fresh)
                    .distinctBy { "${it.host}:${it.port}:${it.kind}" }
                    .take(700)

                if (candidates.isEmpty()) {
                    runOnUiThread {
                        scanButton.isEnabled = true
                        status.text = "هیچ ردیف پراکسی معتبری از سایت خوانده نشد."
                        output.text = "ساختار صفحه ممکن است تغییر کرده باشد یا سایت دسترسی برنامه را مسدود کرده باشد. کمی بعد دوباره امتحان کنید."
                    }
                    return@execute
                }

                runOnUiThread {
                    status.text = "${candidates.size} پراکسی دریافت شد؛ تست اتصال شروع شد..."
                }

                val completion: CompletionService<WorkingProxy?> =
                    ExecutorCompletionService(testExecutor)
                candidates.forEach { candidate ->
                    completion.submit(Callable { testProxy(candidate) })
                }

                val working = mutableListOf<WorkingProxy>()
                var completed = 0
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(180)

                while (completed < candidates.size) {
                    val remaining = deadline - System.nanoTime()
                    if (remaining <= 0) break
                    val future = completion.poll(remaining, TimeUnit.NANOSECONDS) ?: break
                    try {
                        future.get()?.let { working.add(it) }
                    } catch (_: Exception) {
                        // One failed proxy must not stop the rest of the scan.
                    }
                    completed++
                    if (completed % 5 == 0 || completed == candidates.size) {
                        val done = completed
                        val alive = working.size
                        runOnUiThread {
                            status.text = "تست‌شده: $done از ${candidates.size} | پاسخ‌گو: $alive"
                        }
                    }
                }

                val sorted = working.sortedBy { it.latencyMs }
                if (sorted.isNotEmpty()) saveCachedCandidates(sorted)
                runOnUiThread {
                    scanButton.isEnabled = true
                    if (sorted.isEmpty()) {
                        status.text = "از $completed مورد آزمایش‌شده، هیچ‌کدام پاسخ ندادند."
                        output.text = buildString {
                            append("تعداد دریافت‌شده/ذخیره‌شده: ${candidates.size}\\n")
                            append("تعداد واقعاً آزمایش‌شده: $completed\\n")
                            if (cached.isNotEmpty()) append("تعداد پراکسی‌های ذخیره‌شده قبلی: ${cached.size}\\n")
                            if (completed < candidates.size) append("مهلت تست تمام شد؛ همه موارد آزمایش نشدند.\\n")
                            append("پراکسی‌های رایگان ممکن است خاموش باشند یا شبکه شما اتصال آن‌ها را مسدود کند.")
                        }
                    } else {
                        best = sorted.first()
                        workingItems = sorted
                        val httpCount = sorted.count { it.candidate.kind == "HTTP" }
                        val socksCount = sorted.count { it.candidate.kind == "SOCKS5" }
                        status.text = "${sorted.size} پراکسی پاسخ دادند | HTTP: $httpCount | SOCKS5: $socksCount"
                        output.text = buildString {
                            append("HTTP سالم: $httpCount | SOCKS5 سالم: $socksCount\n")
                            append("بهترین گزینه: ${sorted[0].candidate.host}:${sorted[0].candidate.port}\n")
                            append("نوع: ${sorted[0].candidate.kind} | زمان پاسخ: ${sorted[0].latencyMs} ms\n\n")
                            append("فهرست همه پراکسی‌های سالم (نوع هرکدام کنار آدرس):\n")
                            sorted.forEachIndexed { index, item ->
                                append("${index + 1}) ${item.candidate.host}:${item.candidate.port} — ${item.candidate.kind} — ${item.latencyMs} ms\n")
                            }
                            append("\nتست موفق، امنیت یا ناشناس‌بودن پراکسی را تضمین نمی‌کند.")
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    scanButton.isEnabled = true
                    status.text = "خطا در دریافت فهرست: ${e.message ?: e.javaClass.simpleName}"
                    output.text = "اتصال اینترنت را بررسی کنید و دوباره تلاش کنید."
                }
            }
        }
    }

    private fun loadCachedCandidates(): List<Candidate> {
        val raw = getSharedPreferences("proxy_cache", MODE_PRIVATE)
            .getString("working", "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence().mapNotNull { line ->
            val parts = line.split("|")
            if (parts.size != 3) return@mapNotNull null
            val host = parts[0]
            val port = parts[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: return@mapNotNull null
            val kind = parts[2]
            if (!isValidIpv4(host) || kind !in setOf("HTTP", "SOCKS5")) return@mapNotNull null
            Candidate(host, port, kind)
        }.toList()
    }

    private fun saveCachedCandidates(items: List<WorkingProxy>) {
        // Store only endpoints that passed an HTTPS request from this device.
        val value = items.take(100).joinToString("\\n") {
            "${it.candidate.host}|${it.candidate.port}|${it.candidate.kind}"
        }
        getSharedPreferences("proxy_cache", MODE_PRIVATE).edit()
            .putString("working", value)
            .apply()
    }

    private fun fetchCandidates(): List<Candidate> {
        val client = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        // Read several real pagination pages; the first page alone is often
        // dominated by stale/filtered entries and may not contain SOCKS5 rows.
        val pages = (1..5).map { page ->
            if (page == 1) "https://www.freeproxy.world/"
            else "https://www.freeproxy.world/?page=$page"
        } + listOf(
            "https://www.freeproxy.world/?type=socks5",
            "https://www.freeproxy.world/?type=https"
        )
        val found = linkedSetOf<Candidate>()

        // Several independently maintained feeds; these publish proxies that
        // their own checkers recently verified. The app still re-tests every
        // candidate from the user's Android device before showing it as alive.
        val textFeeds = listOf(
            "https://raw.githubusercontent.com/monosans/proxy-list/main/proxies/http.txt",
            "https://raw.githubusercontent.com/monosans/proxy-list/main/proxies/socks5.txt",
        )
        for (feedUrl in textFeeds) {
            try {
                val request = Request.Builder()
                    .url(feedUrl)
                    .header("User-Agent", "ProxyFinder/1.2")
                    .build()
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        response.body?.string().orEmpty().lineSequence().forEach { rawLine ->
                            val raw = rawLine.trim().substringBefore("#")
                            if (raw.isBlank()) return@forEach
                            val line = if (raw.contains("://")) raw else {
                                val scheme = if (feedUrl.endsWith("/socks5.txt")) "socks5" else "http"
                                "$scheme://$raw"
                            }
                            val match = Regex("^(https?|socks5)://([0-9.]+):(\\d+)$",
                                RegexOption.IGNORE_CASE).matchEntire(line) ?: return@forEach
                            val scheme = match.groupValues[1].lowercase(Locale.US)
                            val host = match.groupValues[2]
                            if (!isValidIpv4(host)) return@forEach
                            val port = match.groupValues[3].toIntOrNull()
                                ?.takeIf { it in 1..65535 } ?: return@forEach
                            val kind = if (scheme == "socks5") "SOCKS5" else "HTTP"
                            found.add(Candidate(host, port, kind))
                        }
                    }
                }
            } catch (_: Exception) {
                // A failed feed must not prevent the remaining sources from loading.
            }
        }

        for (pageUrl in pages) {
            val request = Request.Builder()
                .url(pageUrl)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
                .header("Accept", "text/html,application/xhtml+xml")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("سایت فهرست را با کد HTTP ${response.code} برگرداند")
                }
                val html = response.body?.string().orEmpty()
                if (html.isBlank()) throw IllegalStateException("پاسخ سایت خالی بود")

                val document = Jsoup.parse(html, pageUrl)
                val tables = document.select("table")
                for (table in tables) {
                    val rows = table.select("tr")
                    if (rows.size < 2) continue

                    val headerRow = rows.firstOrNull { row ->
                        val labels = row.select("th,td").map { normalize(it.text()) }
                        labels.any { it.contains("ip address") || it == "ip" } &&
                            labels.any { it == "port" } &&
                            labels.any { it == "type" || it.contains("proxy type") }
                    } ?: continue

                    val headers = headerRow.select("th,td").map { normalize(it.text()) }
                    val ipIndex = headers.indexOfFirst { it.contains("ip address") || it == "ip" }
                    val portIndex = headers.indexOfFirst { it == "port" }
                    val typeIndex = headers.indexOfFirst { it == "type" || it.contains("proxy type") }
                    if (ipIndex < 0 || portIndex < 0 || typeIndex < 0) continue

                    val headerPosition = rows.indexOf(headerRow)
                    for (row in rows.drop(headerPosition + 1)) {
                        val cells = row.select("td")
                        if (cells.size <= maxOf(ipIndex, portIndex, typeIndex)) continue
                        val host = cells[ipIndex].text().trim()
                        if (!isValidIpv4(host)) continue
                        val port = cells[portIndex].text().trim().toIntOrNull()
                            ?.takeIf { it in 1..65535 } ?: continue
                        val protocols = normalize(cells[typeIndex].text())
                            .split(Regex("[^a-z0-9]+"))
                            .filter { it.isNotBlank() }
                            .toSet()

                        // The site labels HTTPS-capable HTTP CONNECT proxies as "https".
                        // OkHttp represents both HTTP and HTTPS proxy endpoints as Type.HTTP.
                        if ("http" in protocols || "https" in protocols) {
                            found.add(Candidate(host, port, "HTTP"))
                        }
                        if ("socks5" in protocols) found.add(Candidate(host, port, "SOCKS5"))
                    }
                }
            }
        }
        return found.toList()
    }

    private fun normalize(value: String): String =
        value.trim().lowercase(Locale.US).replace(Regex("\\s+"), " ")

    private fun isValidIpv4(value: String): Boolean {
        val parts = value.split(".")
        return parts.size == 4 && parts.all { part ->
            part.isNotEmpty() && part.all(Char::isDigit) &&
                part.toIntOrNull()?.let { it in 0..255 } == true
        }
    }

    private fun isValidIpAddress(value: String): Boolean {
        val ip = value.trim()
        if (isValidIpv4(ip)) return true
        // Accept IPv6 literals returned by IP-check services as well.
        return ip.contains(':') &&
            ip.matches(Regex("[0-9a-fA-F:]+")) &&
            ip.count { it == ':' } >= 2
    }

    private fun testProxy(candidate: Candidate): WorkingProxy? {
        val proxyType = if (candidate.kind == "SOCKS5") Proxy.Type.SOCKS else Proxy.Type.HTTP
        val proxy = Proxy(proxyType, InetSocketAddress(candidate.host, candidate.port))
        val client = OkHttpClient.Builder()
            .proxy(proxy)
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()

        val urls = if (candidate.kind == "SOCKS5") {
            listOf("https://api.ipify.org/", "https://checkip.amazonaws.com/", "https://icanhazip.com/")
        } else {
            listOf("https://api.ipify.org/", "https://checkip.amazonaws.com/", "https://icanhazip.com/")
        }

        for (url in urls) {
            try {
                val started = System.nanoTime()
                client.newCall(Request.Builder()
                    .url(url)
                    .header("User-Agent", "ProxyFinder/1.1")
                    .build()
                ).execute().use { response ->
                    val body = response.body?.string()?.trim().orEmpty()
                    if (response.isSuccessful && isValidIpAddress(body)) {
                        val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                            .coerceAtLeast(1)
                        return WorkingProxy(candidate, elapsed)
                    }
                }
            } catch (_: Exception) {
                // Try the next test URL.
            }
        }
        return null
    }

    private fun copyBest() {
        val item = best
        if (item == null) {
            status.text = "ابتدا اسکن را کامل کنید تا پراکسی سالمی انتخاب شود."
            return
        }
        val value = "${item.candidate.host}:${item.candidate.port} — ${item.candidate.kind}"
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("Proxy", value))
        status.text = "کپی شد: $value"
    }

    private fun copyTop(limit: Int) {
        val items = workingItems.take(limit)
        if (items.isEmpty()) {
            status.text = "ابتدا اسکن را اجرا کنید تا پراکسی‌های سالم مشخص شوند."
            return
        }
        val value = items.joinToString("\n") {
            "${it.candidate.host}:${it.candidate.port} — ${it.candidate.kind}"
        }
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("Working proxies", value))
        status.text = "${items.size} پراکسی سالم کپی شد."
    }

    override fun onDestroy() {
        scanExecutor.shutdownNow()
        testExecutor.shutdownNow()
        super.onDestroy()
    }
}
