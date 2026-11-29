package com.rahul.filebeam

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.widget.*
import java.io.File
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface

@Suppress("DEPRECATION")
class MainActivity : Activity() {
    private val REQ_PICK = 21
    private val BG = Color.parseColor("#F4F6FB")
    private val INK = Color.parseColor("#1B2330")
    private val SOFT = Color.parseColor("#6B7686")
    private val TEAL = Color.parseColor("#00897B")
    private val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
    private val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

    private var screen = 0
    private val files = ArrayList<FileInfo>()
    private var server: MiniServer? = null
    private val rows = HashMap<String, TextView>()
    private val received = HashMap<String, Uri>()
    private var listBox: LinearLayout? = null
    private var mode = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG; window.navigationBarColor = BG
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        showHome()
    }

    override fun onBackPressed() { if (screen != 0) { stopServer(); showHome() } else super.onBackPressed() }
    override fun onDestroy() { super.onDestroy(); stopServer() }

    // ---------- helpers ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun lp(w: Int = MATCH, h: Int = WRAP, wt: Float = 0f) = LinearLayout.LayoutParams(w, h, wt)
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()
    private fun rounded(c: Int, r: Int) = GradientDrawable().apply { setColor(c); cornerRadius = dp(r).toFloat() }
    private fun tv(t: String, sp: Float, color: Int = INK, bold: Boolean = false) = TextView(this).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun btn(t: String, bg: Int = TEAL, fg: Int = Color.WHITE, sp: Float = 15f, onClick: () -> Unit) = tv(t, sp, fg, true).apply {
        gravity = Gravity.CENTER; setPadding(dp(16), dp(13), dp(16), dp(13)); background = rounded(bg, 14); setOnClickListener { onClick() }
    }
    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14)); background = rounded(Color.WHITE, 16); elevation = dp(1).toFloat()
    }
    private fun wrap(content: View) {
        val f = FrameLayout(this); f.setBackgroundColor(BG)
        f.addView(content, FrameLayout.LayoutParams(MATCH, MATCH))
        f.setOnApplyWindowInsetsListener { v, ins -> v.setPadding(ins.systemWindowInsetLeft, ins.systemWindowInsetTop, ins.systemWindowInsetRight, ins.systemWindowInsetBottom); ins }
        setContentView(f)
    }
    private fun topBar(title: String): View {
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8)) }
        bar.addView(tv("←", 24f, INK, true).apply { setPadding(dp(8), dp(4), dp(16), dp(4)); setOnClickListener { onBackPressed() } })
        bar.addView(tv(title, 19f, INK, true), lp(0, WRAP, 1f))
        return bar
    }
    private fun sizeText(b: Long) = when {
        b < 0 -> ""; b < 1024 -> "$b B"; b < 1024 * 1024 -> "${b / 1024} KB"
        b < 1024L * 1024 * 1024 -> "%.1f MB".format(b / 1048576.0); else -> "%.2f GB".format(b / 1073741824.0)
    }

    // ---------- home ----------
    private fun showHome() {
        screen = 0
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(32), dp(22), dp(22)) }
        root.addView(tv("📡 ફાઇલ બીમ", 32f, INK, true))
        root.addView(tv("ફોન થી ફોન ફાઇલ, ઇન્ટરનેટ વગર", 14f, SOFT))
        fun big(title: String, sub: String, c1: String, c2: String, onClick: () -> Unit): View = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(26), dp(22), dp(26))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.parseColor(c1), Color.parseColor(c2))).apply { cornerRadius = dp(22).toFloat() }
            addView(tv(title, 24f, Color.WHITE, true)); addView(tv(sub, 14f, Color.argb(230, 255, 255, 255)).apply { setPadding(0, dp(6), 0, 0) })
            isClickable = true; setOnClickListener { onClick() }
        }
        root.addView(big("📤  ફાઇલ મોકલો", "ફોટા, વિડિયો, PDF, કંઈ પણ", "#00897B", "#26A69A") { showSendSetup() }, lp().apply { topMargin = dp(34) })
        root.addView(big("📥  ફાઇલ મેળવો", "બીજા ફોન કે કોમ્પ્યુટર થી ફાઇલ લો", "#1565C0", "#42A5F5") { startReceive() }, lp().apply { topMargin = dp(16) })
        val how = card()
        how.addView(tv("કેમ ચાલે છે?", 15f, INK, true))
        how.addView(tv("1. બંને ડિવાઇસ એક જ Wi-Fi પર રાખો, અથવા એક ફોન ની હોટસ્પોટ બીજા માં ચાલુ કરો.\n2. QR સ્કેન કરો અથવા લિંક બ્રાઉઝર માં ખોલો.\n3. સામે વાળા ને એપ ની જરૂર નથી.", 13f, SOFT).apply { setPadding(0, dp(6), 0, 0) })
        root.addView(how, lp().apply { topMargin = dp(26) })
        wrap(root)
    }

    // ---------- send setup ----------
    private fun showSendSetup() {
        screen = 1
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(topBar("📤 ફાઇલ મોકલો"))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(16)) }
        if (files.isEmpty()) col.addView(tv("હજુ કોઈ ફાઇલ પસંદ કરી નથી.\nનીચે ➕ દબાવો.", 15f, SOFT).apply { gravity = Gravity.CENTER; setPadding(0, dp(50), 0, dp(50)) })
        for ((i, f) in files.withIndex()) {
            val c = card(); val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            t.addView(tv(f.name, 15f, INK, true)); t.addView(tv(sizeText(f.size), 12f, SOFT))
            r.addView(t, lp(0, WRAP, 1f))
            r.addView(tv("✕", 20f, SOFT, true).apply { setPadding(dp(12), dp(4), dp(4), dp(4)); setOnClickListener { files.removeAt(i); showSendSetup() } })
            c.addView(r); col.addView(c, lp().apply { topMargin = dp(8) })
        }
        root.addView(ScrollView(this).apply { addView(col); isVerticalScrollBarEnabled = false }, lp(MATCH, 0, 1f))
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(6), dp(16), dp(14)) }
        bottom.addView(btn("➕  ફાઇલ ઉમેરો", Color.WHITE, TEAL, 16f) {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            startActivityForResult(i, REQ_PICK)
        })
        bottom.addView(btn("▶  શેરિંગ શરૂ કરો", TEAL, Color.WHITE, 17f) { if (files.isEmpty()) toast("પહેલા ફાઇલ પસંદ કરો") else startSend() }, lp().apply { topMargin = dp(8) })
        root.addView(bottom)
        wrap(root)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) return
        val uris = ArrayList<Uri>()
        data.clipData?.let { for (i in 0 until it.itemCount) uris.add(it.getItemAt(i).uri) }
        if (uris.isEmpty()) data.data?.let { uris.add(it) }
        for (u in uris) {
            var name = "file"; var size = -1L
            try { contentResolver.query(u, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0) name = c.getString(ni) ?: "file"; if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                } } } catch (e: Exception) { }
            if (files.none { (it.ref as Uri) == u }) files.add(FileInfo(name, size, u))
        }
        showSendSetup()
    }

    // ---------- server ----------
    private fun stopServer() { server?.stop(); server = null; window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }

    private fun localIp(): String? {
        var best: String? = null
        try {
            for (ni in NetworkInterface.getNetworkInterfaces().toList()) {
                val n = ni.name.lowercase()
                if (!ni.isUp || ni.isLoopback || n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("tun") || n.startsWith("dummy") || n.contains("v4-")) continue
                for (a in ni.inetAddresses.toList()) if (a is Inet4Address && a.isSiteLocalAddress) {
                    if (n.startsWith("wlan") || n.startsWith("ap") || n.startsWith("swlan") || n.contains("wifi")) return a.hostAddress
                    if (best == null) best = a.hostAddress
                }
            }
        } catch (e: Exception) { }
        return best
    }

    private fun mimeOf(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private val host = object : Host {
        override fun files(): List<FileInfo> = this@MainActivity.files
        override fun open(i: Int): InputStream = contentResolver.openInputStream(this@MainActivity.files[i].ref as Uri) ?: throw java.io.IOException("open failed")
        override fun saveUpload(name: String, len: Long, input: InputStream, progress: (Long) -> Unit): Boolean {
            return try {
                var total = 0L; val buf = ByteArray(65536)
                if (Build.VERSION.SDK_INT >= 29) {
                    val v = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, mimeOf(name))
                        put(MediaStore.Downloads.RELATIVE_PATH, "Download/FileBeam"); put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return false
                    contentResolver.openOutputStream(uri)?.use { out ->
                        while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); total += n; progress(total) }
                    }
                    v.clear(); v.put(MediaStore.Downloads.IS_PENDING, 0); contentResolver.update(uri, v, null, null)
                    received[name] = uri
                } else {
                    val f = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), name)
                    f.outputStream().use { out -> while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); total += n; progress(total) } }
                }
                true
            } catch (e: Exception) { false }
        }
        override fun event(kind: Int, name: String, done: Long, total: Long) { runOnUiThread { onEvent(kind, name, done, total) } }
    }

    private fun onEvent(kind: Int, name: String, done: Long, total: Long) {
        if (screen != 2) return
        val pct = if (total > 0) (done * 100 / total).toInt() else 0
        var row = rows[name]
        if (row == null && kind == 3) {
            row = tv("", 14f, INK, true).apply { setPadding(dp(14), dp(12), dp(14), dp(12)); background = rounded(Color.WHITE, 12) }
            listBox?.addView(row, 0, lp().apply { topMargin = dp(6) }); rows[name] = row
        }
        row ?: return
        row.text = when (kind) {
            0 -> "$name\n⬇ શરૂ..."; 1 -> "$name\n⬇ $pct%"; 2 -> "$name\n✓ પૂર્ણ થયું"
            3 -> "$name\n⬆ શરૂ..."; 4 -> "$name\n⬆ $pct%"
            5 -> "$name\n✓ સેવ થયું (Download/FileBeam) — ખોલવા ટેપ કરો"
            else -> "$name\n✗ નિષ્ફળ"
        }
        if (kind == 5) row.setOnClickListener {
            val u = received[name]
            if (u != null) try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, mimeOf(name)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) } catch (e: Exception) { toast("ખોલી શકાયું નહીં") }
        }
    }

    private fun startSend() { launch(0) }
    private fun startReceive() { launch(1) }

    private fun launch(m: Int) {
        mode = m
        val ip = localIp()
        if (ip == null) { toast("Wi-Fi સાથે જોડાઓ અથવા હોટસ્પોટ ચાલુ કરો"); return }
        stopServer()
        val chars = "abcdefghijkmnpqrstuvwxyz23456789"; val r = java.util.Random()
        val token = (1..6).map { chars[r.nextInt(chars.length)] }.joinToString("")
        val s = MiniServer(m, token, host)
        if (!s.start(8080)) { toast("સર્વર શરૂ ન થયું"); return }
        server = s
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        showSharing("http://$ip:${s.port}/$token/")
    }

    // ---------- sharing screen ----------
    private fun qrBitmap(text: String): Bitmap {
        val m = Qr.encode(text); val n = m.size + 8
        val k = maxOf(1, 700 / n); val px = n * k
        val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.drawColor(Color.WHITE)
        val p = Paint().apply { color = Color.BLACK }
        for (y in m.indices) for (x in m.indices) if (m[y][x]) c.drawRect(((x + 4) * k).toFloat(), ((y + 4) * k).toFloat(), ((x + 5) * k).toFloat(), ((y + 5) * k).toFloat(), p)
        return b
    }

    private fun showSharing(url: String) {
        screen = 2; rows.clear(); received.clear()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(topBar(if (mode == 0) "📤 શેરિંગ ચાલુ છે" else "📥 મેળવવા તૈયાર"))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(16), dp(4), dp(16), dp(16)) }
        col.addView(tv(if (mode == 0) "સામે વાળા ના ફોન માં આ QR સ્કેન કરો, અથવા લિંક બ્રાઉઝર માં ખોલો." else "મોકલનાર ના ફોન/કોમ્પ્યુટર માં આ QR સ્કેન કરો, અથવા લિંક બ્રાઉઝર માં ખોલો.", 14f, SOFT).apply { gravity = Gravity.CENTER })
        val iv = ImageView(this).apply { setImageBitmap(qrBitmap(url)); background = rounded(Color.WHITE, 16); setPadding(dp(8), dp(8), dp(8), dp(8)) }
        col.addView(iv, lp(dp(250), dp(250)).apply { topMargin = dp(12); gravity = Gravity.CENTER_HORIZONTAL })
        col.addView(tv(url, 15f, TEAL, true).apply { gravity = Gravity.CENTER; setTextIsSelectable(true); setPadding(0, dp(12), 0, dp(6)) })
        val b = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        b.addView(btn("📋 કોપી", Color.WHITE, TEAL, 14f) {
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("link", url)); toast("કોપી થયું")
        }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(8) })
        b.addView(btn("📤 લિંક શેર", Color.WHITE, TEAL, 14f) {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), "શેર કરો"))
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        col.addView(b, lp())
        col.addView(tv(if (mode == 0) "ફાઇલ ના ડાઉનલોડ પૂર્ણ થાય ત્યાં સુધી આ સ્ક્રીન ખુલ્લી રાખો." else "⚠️ આ લિંક જેની પાસે હોય તે તમારા ફોન માં ફાઇલ મોકલી શકે. કામ પૂરું થાય એટલે બંધ કરો.", 12f, SOFT).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(6)) })
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listBox = box
        if (mode == 0) for (f in files) {
            val row = tv("${f.name}\n⏳ ${sizeText(f.size)}", 14f, INK, true).apply { setPadding(dp(14), dp(12), dp(14), dp(12)); background = rounded(Color.WHITE, 12) }
            rows[f.name] = row; box.addView(row, lp().apply { topMargin = dp(6) })
        } else box.addView(tv("આવેલી ફાઇલો અહીં દેખાશે.", 13f, SOFT).apply { setPadding(0, dp(8), 0, 0) })
        col.addView(box, lp())
        root.addView(ScrollView(this).apply { addView(col); isVerticalScrollBarEnabled = false }, lp(MATCH, 0, 1f))
        root.addView(btn("⏹  બંધ કરો", Color.parseColor("#C62828"), Color.WHITE, 16f) { stopServer(); showHome() }, lp().apply { setMargins(dp(16), dp(6), dp(16), dp(14)) })
        wrap(root)
    }
}
