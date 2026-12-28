package com.example.proxyfinder

import android.app.Activity
import android.os.Bundle
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.widget.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class Candidate(val host: String, val port: Int, val kind: String)
data class WorkingProxy(val candidate: Candidate, val latencyMs: Long)

class MainActivity : Activity() {
    private val pool = Executors.newFixedThreadPool(12)
    private lateinit var status: TextView
    private lateinit var output: TextView
    private lateinit var scan: Button
    private var best: WorkingProxy? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 32, 28, 24)
        }
        layout.addView(TextView(this).apply {
            text = "Proxy Finder"
            textSize = 26f
            setTypeface(null, Typeface.BOLD)
        })
        layout.addView(TextView(this).apply {
            text = "یافتن و آزمایش خودکار پراکسی‌های HTTP و SOCKS5"
            textSize = 16f
        })
        scan = Button(this).apply {
            text = "پیدا کردن بهترین پراکسی"
            setOnClickListener { startScan() }
        }
        status = TextView(this).apply { text = "برای شروع دکمه را بزنید."; textSize = 15f }
        output = TextView(this).apply { textSize = 15f }
        layout.addView(scan)
        layout.addView(status)
        layout.addView(output)
        layout.addView(Button(this).apply {
            text = "کپی Host و Port"
            setOnClickListener { copyBest() }
        })
        layout.addView(TextView(this).apply {
            text = "این برنامه تنظیمات Psiphon را خودکار تغییر نمی‌دهد. اگر نسخه Psiphon شما پراکسی بالادستی را پشتیبانی می‌کند، Host و Port را دستی وارد کنید. پراکسی عمومی ممکن است ناامن باشد؛ برای حساب‌ها و اطلاعات حساس استفاده نکنید."
            textSize = 13f
        })
        setContentView(ScrollView(this).apply { addView(layout) })
    }

    private fun startScan() {
        scan.isEnabled = false
        status.text = "در حال دریافت فهرست..."
        output.text = ""
        best = null
        pool.execute {
            try {
                val candidates = fetchCandidates().distinctBy { "${it.host}:${it.port}:${it.kind}" }.take(180)
                runOnUiThread { status.text = "${candidates.size} مورد پیدا شد؛ در حال آزمایش..." }
                val futures = candidates.map { c -> pool.submit<WorkingProxy?> { testProxy(c) } }
                val alive = futures.mapNotNull {
                    try { it.get(10, TimeUnit.SECONDS) } catch (_: Exception) { null }
                }.sortedBy { it.latencyMs }
                runOnUiThread {
                    scan.isEnabled = true
                    if (alive.isEmpty()) {
                        status.text = "پراکسی قابل‌استفاده‌ای پیدا نشد."
                        output.text = "ممکن است سایت در دسترس نباشد یا پراکسی‌ها غیرفعال باشند."
                    } else {
                        best = alive.first()
                        status.text = "${alive.size} پراکسی پاسخ دادند."
                        output.text = buildString {
                            append("بهترین گزینه: ${alive[0].candidate.host}:${alive[0].candidate.port}\n")
                            append("نوع: ${alive[0].candidate.kind} | زمان پاسخ: ${alive[0].latencyMs} ms\n\n")
                            append("سه گزینه برتر:\n")
                            alive.take(3).forEachIndexed { i, p ->
                                append("${i + 1}) ${p.candidate.host}:${p.candidate.port} — ${p.latencyMs} ms\n")
                            }
                            append("\nتست موفق، امنیت یا ناشناس‌بودن پراکسی را تضمین نمی‌کند.")
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    scan.isEnabled = true
                    status.text = "خطا: ${e.message ?: "دریافت فهرست ناموفق بود"}"
                }
            }
        }
    }

    private fun fetchCandidates(): List<Candidate> {
        val client = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS).build()
        val request = Request.Builder().url("https://www.freeproxy.world/")
            .header("User-Agent", "Mozilla/5.0 (Android) ProxyFinder/1.0").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            val doc = Jsoup.parse(response.body?.string() ?: error("صفحه خالی است"))
            val result = mutableListOf<Candidate>()
            val ipRe = Regex("""(?<![0-9.])((?:[0-9]{1,3}\.){3}[0-9]{1,3})(?![0-9.])""")
            for (row in doc.select("tr")) {
                val text = row.text()
                val ip = ipRe.find(text)?.groupValues?.get(1) ?: continue
                val port = row.select("td").asSequence()
                    .flatMap { Regex("""\b([1-9][0-9]{1,4})\b""").findAll(it.text()).map { m -> m.groupValues[1].toIntOrNull() } }
                    .firstOrNull { it != null && it in 1..65535 } ?: continue
                val lower = text.lowercase()
                val kind = when {
                    "socks5" in lower -> "SOCKS5"
                    "socks4" in lower -> "SOCKS4"
                    else -> "HTTP"
                }
                if (kind != "SOCKS4") result.add(Candidate(ip, port, kind))
            }
            return result
        }
    }

    private fun testProxy(c: Candidate): WorkingProxy? {
        val type = if (c.kind == "SOCKS5") Proxy.Type.SOCKS else Proxy.Type.HTTP
        val proxy = Proxy(type, InetSocketAddress(c.host, c.port))
        val client = OkHttpClient.Builder().proxy(proxy)
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(7, TimeUnit.SECONDS).build()
        val urls = if (c.kind == "SOCKS5")
            listOf("https://api.ipify.org/", "http://api.ipify.org/")
        else
            listOf("http://api.ipify.org/", "https://api.ipify.org/")
        for (url in urls) {
            try {
                val start = System.nanoTime()
                client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                    val body = response.body?.string()?.trim().orEmpty()
                    if (response.isSuccessful &&
                        Regex("""(?:[0-9]{1,3}\\.){3}[0-9]{1,3}""").matches(body)) {
                        return WorkingProxy(c, ((System.nanoTime() - start) / 1_000_000).coerceAtLeast(1))
                    }
                }
            } catch (_: Exception) { }
        }
        return null
    }

    private fun copyBest() {
        val item = best
        if (item == null) {
            status.text = "ابتدا پراکسی‌ها را آزمایش کنید."
            return
        }
        val value = "${item.candidate.host}:${item.candidate.port}"
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("Proxy", value))
        status.text = "کپی شد: $value"
    }

    override fun onDestroy() {
        pool.shutdownNow()
        super.onDestroy()
    }
}