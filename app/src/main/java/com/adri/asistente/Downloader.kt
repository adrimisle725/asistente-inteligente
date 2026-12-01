package com.adri.asistente

import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong

/** Descarga en paralelo (varias conexiones a la vez) con reanudación. */
class Downloader(private val url: String, private val dest: File, private val parts: Int = 8) {
    val done = AtomicLong(0)
    @Volatile var total = 0L
    @Volatile var cancelled = false

    private fun open(range: String?): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = 20000; c.readTimeout = 30000
        c.setRequestProperty("User-Agent", "AsistenteInteligente/1.0")
        if (range != null) c.setRequestProperty("Range", range)
        return c
    }

    fun run(prefs: android.content.SharedPreferences): Boolean {
        if (dest.exists() && dest.length() > 1_000_000) { total = dest.length(); done.set(total); return true }
        val head = open("bytes=0-0")
        val cr = head.getHeaderField("Content-Range")
        total = cr?.substringAfter("/")?.trim()?.toLongOrNull() ?: head.contentLengthLong
        head.disconnect()
        if (total <= 0) return false
        val tmp = File(dest.path + ".part")
        val key = "dl_" + total
        if (!tmp.exists() || tmp.length() != total) { RandomAccessFile(tmp, "rw").use { it.setLength(total) }; val e = prefs.edit(); for (i in 0 until parts) e.putLong("${key}_$i", 0); e.apply() }
        val size = total / parts
        val progress = LongArray(parts) { prefs.getLong("${key}_$it", 0) }
        done.set(progress.sum())
        val errors = java.util.concurrent.atomic.AtomicInteger(0)
        val threads = (0 until parts).map { i ->
            Thread {
                val start = i * size
                val end = if (i == parts - 1) total - 1 else start + size - 1
                var tries = 0
                while (!cancelled && start + progress[i] <= end && tries < 30) {
                    try {
                        val from = start + progress[i]
                        val c = open("bytes=$from-$end")
                        c.inputStream.use { ins ->
                            RandomAccessFile(tmp, "rw").use { raf ->
                                raf.seek(from)
                                val buf = ByteArray(262144)
                                while (!cancelled) {
                                    val n = ins.read(buf); if (n < 0) break
                                    raf.write(buf, 0, n); progress[i] += n; done.addAndGet(n.toLong())
                                    if (progress[i] % (4 * 1024 * 1024) < n) prefs.edit().putLong("${key}_$i", progress[i]).apply()
                                }
                            }
                        }
                        c.disconnect()
                    } catch (e: Exception) { tries++; try { Thread.sleep(1500) } catch (_: Exception) {} }
                }
                prefs.edit().putLong("${key}_$i", progress[i]).apply()
                if (start + progress[i] <= end) errors.incrementAndGet()
            }.also { it.start() }
        }
        threads.forEach { it.join() }
        if (errors.get() > 0 || cancelled) return false
        return tmp.renameTo(dest)
    }
}
