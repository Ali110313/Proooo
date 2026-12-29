package com.laughbar.app

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.text.Html
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.xmlpull.v1.XmlPullParserFactory
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

data class JokeItem(val title: String, val source: String, val link: String, val date: String, val description: String = "")

object RssFeeds {
    private val feeds = listOf(
        "https://news.google.com/rss/search?q=جوک+OR+لطیفه&hl=fa&gl=IR&ceid=IR:fa",
        "https://news.google.com/rss/search?q=طنز+خنده+دار&hl=fa&gl=IR&ceid=IR:fa",
        "https://news.google.com/rss/search?q=مطالب+طنز&hl=fa&gl=IR&ceid=IR:fa"
    )
    fun fetch(): List<JokeItem> = feeds.flatMap { try { parse(it) } catch (_: Exception) { emptyList() } }
        .distinctBy { it.link }.take(70)

    private fun parse(address: String): List<JokeItem> {
        val c = URL(address).openConnection() as HttpURLConnection
        c.connectTimeout = 12000; c.readTimeout = 15000
        c.setRequestProperty("User-Agent", "LaughbarAndroid/1.0")
        try {
            c.inputStream.use { input ->
                val p = XmlPullParserFactory.newInstance().newPullParser()
                p.setInput(input, "UTF-8")
                val out = mutableListOf<JokeItem>()
                var inside = false; var title = ""; var link = ""; var source = "Google News"; var date = ""; var description = ""
                var event = p.eventType
                while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                    if (event == org.xmlpull.v1.XmlPullParser.START_TAG) {
                        when (p.name) {
                            "item" -> { inside = true; title = ""; link = ""; source = "Google News"; date = ""; description = "" }
                            "title" -> if (inside) title = p.nextText()
                            "link" -> if (inside) link = p.nextText()
                            "source" -> if (inside) source = p.nextText()
                            "pubDate" -> if (inside) date = p.nextText().take(16)
                            "description" -> if (inside) description = p.nextText()
                        }
                    } else if (event == org.xmlpull.v1.XmlPullParser.END_TAG && p.name == "item" && inside) {
                        if (title.isNotBlank() && link.startsWith("https://")) out.add(JokeItem(title, source, link, date, description))
                        inside = false
                    }
                    event = p.next()
                }
                return out
            }
        } finally { c.disconnect() }
    }
}

class MainActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private var items = emptyList<JokeItem>()
    private var favoritesOnly = false
    private fun prefs() = getSharedPreferences("laughbar", MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scheduleDailyRefresh()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(20, 20, 20, 12); setBackgroundColor(0xFFFFF8EE.toInt())
        }
        root.addView(TextView(this).apply {
            text = "😂 خنده‌بار"; textSize = 30f; gravity = Gravity.CENTER
            setTextColor(0xFF542B16.toInt()); setTypeface(null, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "هر روز، لبخندی تازه"; textSize = 15f; gravity = Gravity.CENTER; setTextColor(0xFF795548.toInt())
        })
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.addView(Button(this).apply { text = "تازه‌سازی"; setOnClickListener { refresh() } },
            LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(Button(this).apply {
            text = "علاقه‌مندی‌ها"; setOnClickListener { favoritesOnly = !favoritesOnly; render() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar)
        status = TextView(this).apply { textSize = 14f; setPadding(4, 10, 4, 10); setTextColor(0xFF5D4037.toInt()) }
        root.addView(status)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        loadCache()
        if (items.isEmpty() || System.currentTimeMillis() - prefs().getLong("last_sync", 0L) > 86400000L) refresh()
        else { status.text = "مطالب ذخیره‌شده؛ برای تازه‌سازی دکمه را بزن."; render() }
    }

    private fun scheduleDailyRefresh() {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val request = PeriodicWorkRequestBuilder<DailyFetchWorker>(24, TimeUnit.HOURS).setConstraints(constraints).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("laughbar_daily", ExistingPeriodicWorkPolicy.KEEP, request)
    }

    private fun loadCache() {
        items = prefs().getString("cache", "").orEmpty().lineSequence().mapNotNull { line ->
            val p = line.split("\t", limit = 5); if (p.size >= 4) JokeItem(p[0], p[1], p[2], p[3], p.getOrElse(4) { "" }) else null
        }.toList()
    }

    private fun refresh() {
        status.text = "در حال دریافت جوک‌ها و مطالب طنز تازه..."
        Thread {
            val fresh = RssFeeds.fetch()
            val merged = (fresh + items).distinctBy { it.link }.take(100)
            if (fresh.isNotEmpty()) prefs().edit().putString("cache", merged.joinToString("\n") {
                listOf(it.title, it.source, it.link, it.date, it.description.replace("\t", " ").replace("\n", " ")).joinToString("\t")
            }).putLong("last_sync", System.currentTimeMillis()).apply()
            runOnUiThread {
                items = merged
                status.text = if (fresh.isEmpty()) "فعلاً مطلب تازه‌ای دریافت نشد؛ مطالب قبلی حفظ شده‌اند."
                    else "${fresh.size} مطلب تازه دریافت شد."
                render()
            }
        }.start()
    }

    private fun render() {
        list.removeAllViews()
        val saved = prefs().getStringSet("favorites", emptySet()) ?: emptySet()
        val shown = if (favoritesOnly) items.filter { saved.contains(it.link) } else items
        if (shown.isEmpty()) list.addView(TextView(this).apply {
            text = if (favoritesOnly) "هنوز مطلبی ذخیره نکرده‌ای." else "مطلبی نیست؛ تازه‌سازی را بزن."
            textSize = 16f; setPadding(12, 24, 12, 24)
        })
        shown.forEach { item ->
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(14, 12, 14, 12); setBackgroundColor(-1) }
            card.addView(TextView(this).apply {
                text = item.title; textSize = 18f; setTextColor(0xFF3E2723.toInt()); setTypeface(null, Typeface.BOLD)
            })
            card.addView(TextView(this).apply {
                text = "${item.source} • ${item.date}"; textSize = 12f; setTextColor(0xFF8D6E63.toInt()); setPadding(0, 5, 0, 5)
            })
            val body = Html.fromHtml(item.description, Html.FROM_HTML_MODE_COMPACT).toString().trim()
            card.addView(TextView(this).apply {
                text = if (body.isNotBlank()) body else "خلاصه‌ای از این مطلب در خوراک خبری موجود نیست."
                textSize = 15f; setTextColor(0xFF4E342E.toInt()); setPadding(0, 8, 0, 12)
            })
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(Button(this@MainActivity).apply {
                text = "مشاهده منبع"; setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.link))) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            actions.addView(Button(this@MainActivity).apply {
                text = if (saved.contains(item.link)) "★ ذخیره" else "☆ علاقه‌مندی"
                setOnClickListener {
                    val set = (prefs().getStringSet("favorites", emptySet()) ?: emptySet()).toMutableSet()
                    if (!set.add(item.link)) set.remove(item.link)
                    prefs().edit().putStringSet("favorites", set).apply(); render()
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            actions.addView(Button(this@MainActivity).apply {
                text = "اشتراک"; setOnClickListener {
                    val i = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, "${item.title}\n${item.link}") }
                    startActivity(Intent.createChooser(i, "اشتراک مطلب"))
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(actions); list.addView(card); list.addView(View(this).apply { minimumHeight = 10 })
        }
    }
}

class DailyFetchWorker(context: android.content.Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result = try {
        val fresh = RssFeeds.fetch()
        if (fresh.isNotEmpty()) {
            val prefs = applicationContext.getSharedPreferences("laughbar", android.content.Context.MODE_PRIVATE)
            val old = prefs.getString("cache", "").orEmpty()
            val oldLinks = old.lineSequence().mapNotNull { it.split("\t").getOrNull(2) }.toSet()
            val combined = (fresh.filterNot { oldLinks.contains(it.link) }.map {
                listOf(it.title, it.source, it.link, it.date, it.description.replace("\t", " ").replace("\n", " ")).joinToString("\t")
            } + old.lineSequence().filter { it.isNotBlank() }.toList()).take(100)
            prefs.edit().putString("cache", combined.joinToString("\n")).putLong("last_sync", System.currentTimeMillis()).apply()
        }
        Result.success()
    } catch (_: Exception) { Result.retry() }
}
