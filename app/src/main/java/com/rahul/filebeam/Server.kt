package com.rahul.filebeam

import java.io.*
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.Executors

class FileInfo(val name: String, val size: Long, val ref: Any? = null)

interface Host {
    fun files(): List<FileInfo>
    fun open(i: Int): InputStream
    /** Save an uploaded file; read exactly `len` bytes from input. */
    fun saveUpload(name: String, len: Long, input: InputStream, progress: (Long) -> Unit): Boolean
    /** kind: 0 dl-start 1 dl-progress 2 dl-done 3 up-start 4 up-progress 5 up-done 6 failed */
    fun event(kind: Int, name: String, done: Long, total: Long)
}

class LimitedInput(private val inp: InputStream, private var left: Long) : InputStream() {
    override fun read(): Int { if (left <= 0) return -1; val b = inp.read(); if (b >= 0) left--; return b }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (left <= 0) return -1
        val n = inp.read(b, off, minOf(len.toLong(), left).toInt())
        if (n > 0) left -= n
        return n
    }
    fun remaining() = left
}

/** Tiny HTTP server. mode 0 = send (serve files), mode 1 = receive (accept uploads). */
class MiniServer(private val mode: Int, val token: String, private val host: Host) {
    var port = 0
    @Volatile var running = false
    private var ss: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()

    fun start(preferred: Int = 8080): Boolean {
        return try {
            ss = try { ServerSocket(preferred) } catch (e: Exception) { ServerSocket(0) }
            port = ss!!.localPort; running = true
            Thread {
                while (running) {
                    try { val s = ss!!.accept(); pool.execute { try { handle(s) } catch (e: Exception) { } } }
                    catch (e: Exception) { if (!running) break }
                }
            }.apply { isDaemon = true }.start()
            true
        } catch (e: Exception) { false }
    }

    fun stop() { running = false; try { ss?.close() } catch (e: Exception) { }; pool.shutdownNow() }

    private fun readHead(inp: InputStream): String? {
        val sb = ByteArrayOutputStream()
        var state = 0
        while (sb.size() < 16384) {
            val b = inp.read(); if (b < 0) return null
            sb.write(b)
            state = when { b == 13 && (state == 0 || state == 2) -> state + 1; b == 10 && (state == 1 || state == 3) -> state + 1; else -> 0 }
            if (state == 4) return sb.toString("UTF-8").removeSuffix("\r\n\r\n")
        }
        return null
    }

    private fun respond(out: OutputStream, code: Int, type: String, body: ByteArray, extra: String = "") {
        val msg = when (code) { 200 -> "OK"; 302 -> "Found"; 404 -> "Not Found"; 411 -> "Length Required"; else -> "Error" }
        out.write(("HTTP/1.1 $code $msg\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n$extra\r\n").toByteArray())
        out.write(body); out.flush()
    }
    private fun respondText(out: OutputStream, code: Int, text: String) = respond(out, code, "text/plain; charset=utf-8", text.toByteArray())

    private fun handle(s: Socket) {
        s.use { sock ->
            sock.soTimeout = 60000
            val inp = BufferedInputStream(sock.getInputStream(), 16384)
            val out = BufferedOutputStream(sock.getOutputStream(), 65536)
            val head = readHead(inp) ?: return
            val lines = head.split("\r\n")
            val parts = lines[0].split(" ")
            if (parts.size < 2) return
            val method = parts[0]; val path = parts[1].substringBefore('?')
            val headers = HashMap<String, String>()
            for (l in lines.drop(1)) { val i = l.indexOf(':'); if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim() }
            val base = "/$token"
            when {
                method == "GET" && path == base -> respond(out, 302, "text/plain", ByteArray(0), "Location: $base/\r\n")
                method == "GET" && path == "$base/" -> respond(out, 200, "text/html; charset=utf-8", page().toByteArray())
                mode == 0 && method == "GET" && path.startsWith("$base/f/") -> serveFile(out, path.removePrefix("$base/f/").substringBefore('/').toIntOrNull())
                mode == 1 && method == "POST" && path == "$base/up" -> receive(inp, out, headers)
                else -> respondText(out, 404, "Not found")
            }
            out.flush()
        }
    }

    private fun serveFile(out: OutputStream, idx: Int?) {
        val list = host.files()
        if (idx == null || idx !in list.indices) { respondText(out, 404, "No such file"); return }
        val f = list[idx]
        host.event(0, f.name, 0, f.size)
        try {
            host.open(idx).use { ins ->
                val enc = URLEncoder.encode(f.name, "UTF-8").replace("+", "%20")
                val ascii = f.name.map { if (it.code in 32..126 && it != '"' && it != '\\') it else '_' }.joinToString("")
                val sb = StringBuilder("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nConnection: close\r\n")
                if (f.size >= 0) sb.append("Content-Length: ${f.size}\r\n")
                sb.append("Content-Disposition: attachment; filename=\"$ascii\"; filename*=UTF-8''$enc\r\n\r\n")
                out.write(sb.toString().toByteArray())
                val buf = ByteArray(65536); var total = 0L; var lastEv = 0L
                while (true) {
                    val n = ins.read(buf); if (n < 0) break
                    out.write(buf, 0, n); total += n
                    val now = System.currentTimeMillis()
                    if (now - lastEv > 200) { lastEv = now; host.event(1, f.name, total, f.size) }
                }
                out.flush()
                host.event(2, f.name, total, f.size)
            }
        } catch (e: IOException) { host.event(6, f.name, 0, f.size) }
    }

    private fun clean(name: String): String {
        var n = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().trimStart('.')
        if (n.length > 120) n = n.take(120)
        return if (n.isBlank()) "file" else n
    }

    private fun receive(inp: InputStream, out: OutputStream, headers: Map<String, String>) {
        val len = headers["content-length"]?.toLongOrNull()
        if (len == null || len < 0) { respondText(out, 411, "Length required"); return }
        val name = clean(try { URLDecoder.decode(headers["x-filename"] ?: "file", "UTF-8") } catch (e: Exception) { "file" })
        host.event(3, name, 0, len)
        val lim = LimitedInput(inp, len)
        var lastEv = 0L
        val ok = try {
            host.saveUpload(name, len, lim) { done ->
                val now = System.currentTimeMillis()
                if (now - lastEv > 200) { lastEv = now; host.event(4, name, done, len) }
            }
        } catch (e: Exception) { false }
        if (ok && lim.remaining() == 0L) { host.event(5, name, len, len); respondText(out, 200, "OK") }
        else { host.event(6, name, 0, len); respondText(out, 500, "Failed") }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun size(b: Long): String = when {
        b < 0 -> ""; b < 1024 -> "$b B"; b < 1024 * 1024 -> "${b / 1024} KB"
        b < 1024L * 1024 * 1024 -> "%.1f MB".format(b / 1048576.0); else -> "%.2f GB".format(b / 1073741824.0)
    }

    private val CSS = "body{font-family:sans-serif;margin:0;background:#f4f6fb;color:#1b2330}.w{max-width:560px;margin:0 auto;padding:20px}" +
        "h1{font-size:22px}.c{background:#fff;border-radius:14px;padding:14px 16px;margin:10px 0;display:flex;justify-content:space-between;align-items:center;gap:10px}" +
        "a.b,button{background:#00897b;color:#fff;border:0;border-radius:10px;padding:10px 16px;font-size:15px;text-decoration:none;cursor:pointer}" +
        ".s{color:#6b7686;font-size:13px}.n{word-break:break-all;font-weight:600}"

    private fun page(): String {
        val sb = StringBuilder("<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>File Beam</title><style>$CSS</style></head><body><div class=w>")
        if (mode == 0) {
            sb.append("<h1>📥 ફાઇલ ડાઉનલોડ કરો</h1><div class=s>Download your files below</div>")
            host.files().forEachIndexed { i, f ->
                val enc = URLEncoder.encode(f.name, "UTF-8").replace("+", "%20")
                sb.append("<div class=c><div><div class=n>${esc(f.name)}</div><div class=s>${size(f.size)}</div></div><a class=b href='f/$i/$enc'>⬇</a></div>")
            }
        } else {
            sb.append("<h1>📤 ફાઇલ મોકલો</h1><div class=s>Send files to this phone</div>")
            sb.append("<div class=c><input type=file id=f multiple><button onclick='go()'>Upload</button></div><div id=l></div>")
            sb.append("<script>function go(){var fs=document.getElementById('f').files;for(var i=0;i<fs.length;i++)up(fs[i]);}" +
                "function up(file){var l=document.getElementById('l');var r=document.createElement('div');r.className='c';r.textContent=file.name+'  0%';l.appendChild(r);" +
                "var x=new XMLHttpRequest();x.open('POST','up');x.setRequestHeader('X-Filename',encodeURIComponent(file.name));" +
                "x.upload.onprogress=function(e){if(e.lengthComputable)r.textContent=file.name+'  '+Math.round(e.loaded*100/e.total)+'%';};" +
                "x.onload=function(){r.textContent=file.name+(x.status==200?'  ✓ Done':'  ✗ Failed');};" +
                "x.onerror=function(){r.textContent=file.name+'  ✗ Failed';};x.send(file);}</script>")
        }
        sb.append("</div></body></html>")
        return sb.toString()
    }
}
