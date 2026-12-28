package com.freedom.vpn

import android.content.Intent
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.net.VpnService
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import java.io.ByteArrayInputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private lateinit var editor: EditText
    private lateinit var status: TextView
    private lateinit var backend: GoBackend
    private val worker = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("freedom_vpn", MODE_PRIVATE) }
    private var configText = ""
    private val tunnel = object : Tunnel {
        override fun getName(): String = "Freedom"
        override fun onStateChange(newState: Tunnel.State) {
            runOnUiThread { status.text = if (newState == Tunnel.State.UP) "وضعیت: متصل" else "وضعیت: قطع" }
        }
    }

    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) connectTunnel()
        else status.text = "مجوز VPN داده نشد"
    }

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                editor.setText(text)
                configText = text
                saveConfig(text)
                status.text = "کانفیگ وارد شد؛ برای اتصال آماده است"
            } catch (e: Exception) {
                status.text = "خطا در خواندن فایل: ${e.message}"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        backend = GoBackend(applicationContext)
        configText = loadConfig()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 36, 28, 24)
            setBackgroundColor(0xFF101827.toInt())
        }
        fun label(value: String, size: Float = 16f) = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(0xFFF3F6FC.toInt())
            setPadding(0, 10, 0, 10)
        }
        val heading = label("FREEDOM VPN", 26f)
        root.addView(heading)
        root.addView(label("اتصال امن با WireGuard", 16f))
        status = label("وضعیت: آماده", 15f)
        root.addView(status)

        editor = EditText(this).apply {
            hint = "متن کانفیگ WireGuard را اینجا وارد کن"
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF9AA8BC.toInt())
            setBackgroundColor(0xFF243247.toInt())
            minLines = 9
            maxLines = 14
            gravity = android.view.Gravity.TOP
            setPadding(14, 14, 14, 14)
            setText(configText)
        }
        root.addView(editor, LinearLayout.LayoutParams(-1, 0, 1f))

        fun action(title: String, run: () -> Unit) {
            val button = Button(this).apply {
                text = title
                setOnClickListener { run() }
            }
            root.addView(button, LinearLayout.LayoutParams(-1, -2))
        }
        action("دریافت کانفیگ رایگان (بدون VPNBook)") {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://freevpnnet.com/create")))
            } catch (_: Exception) {
                status.text = "مرورگر در دسترس نیست"
            }
        }
        root.addView(label("این گزینه سرویس جایگزین را باز می‌کند. در صورت موجود بودن سرور رایگان، کانفیگ WireGuard را بساز و سپس از دکمهٔ وارد کردن فایل انتخاب کن.", 12f))
        action("وارد کردن فایل کانفیگ (.conf)") {
            filePicker.launch(arrayOf("text/*", "application/octet-stream"))
        }
        action("ذخیره کانفیگ") {
            configText = editor.text.toString()
            if (configText.isBlank()) status.text = "ابتدا کانفیگ را وارد کن"
            else {
                saveConfig(configText)
                status.text = "کانفیگ در حافظه خصوصی برنامه ذخیره شد"
            }
        }
        action("اتصال") {
            configText = editor.text.toString()
            if (configText.isBlank()) {
                status.text = "ابتدا فایل یا متن کانفیگ WireGuard را وارد کن"
            } else {
                saveConfig(configText)
                val intent = VpnService.prepare(this)
                if (intent != null) vpnPermission.launch(intent) else connectTunnel()
            }
        }
        action("قطع اتصال") { disconnectTunnel() }
        root.addView(label("برای اتصال واقعی، کانفیگ معتبر سرور WireGuard لازم است. این برنامه سرور رایگان یا اشتراک آماده ندارد.", 12f))
        setContentView(root)
    }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey("freedom_config_key", null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder("freedom_config_key", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }

    private fun saveConfig(value: String) {
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val packed = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            prefs.edit().putString("wg_config_enc", Base64.encodeToString(packed, Base64.NO_WRAP)).remove("wg_config").apply()
        } catch (e: Exception) { status.text = "ذخیره امن کانفیگ ناموفق بود: ${e.message}" }
    }

    private fun loadConfig(): String {
        return try {
            val packedText = prefs.getString("wg_config_enc", null) ?: return ""
            val packed = Base64.decode(packedText, Base64.NO_WRAP)
            if (packed.size < 13) return ""
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, packed.copyOfRange(0, 12)))
            String(cipher.doFinal(packed.copyOfRange(12, packed.size)), Charsets.UTF_8)
        } catch (_: Exception) { "" }
    }

    private fun connectTunnel() {
        status.text = "در حال برقراری اتصال..."
        worker.execute {
            try {
                val config = Config.parse(ByteArrayInputStream(configText.toByteArray(Charsets.UTF_8)))
                backend.setState(tunnel, Tunnel.State.UP, config)
                runOnUiThread { status.text = "درخواست اتصال ارسال شد؛ در حال بررسی تونل" }
            } catch (e: Exception) {
                runOnUiThread { status.text = "اتصال ناموفق: ${e.message}" }
            }
        }
    }

    private fun disconnectTunnel() {
        status.text = "در حال قطع اتصال..."
        worker.execute {
            try {
                backend.setState(tunnel, Tunnel.State.DOWN, null)
                runOnUiThread { status.text = "وضعیت: قطع" }
            } catch (e: Exception) {
                runOnUiThread { status.text = "خطا در قطع اتصال: ${e.message}" }
            }
        }
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }
}
