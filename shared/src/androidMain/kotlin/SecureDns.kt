package com.moviesstreaming

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Addresses over https when that is set. Where the resolver itself can't be reached, the system is asked, so nothing stops working. */
class SecureDns : Dns {
    private class Kept(val until: Long, val found: List<InetAddress>)
    private val kept = ConcurrentHashMap<String, Kept>()
    private val locks = ConcurrentHashMap<String, Any>()
    /** An extension's search asks dozens of hosts at once; the system's resolver chokes on that burst (stray EAI_NODATA failures for minutes). */
    private val gate = Semaphore(6, true)
    @Volatile private var url = ""
    @Volatile private var at: List<InetAddress> = emptyList()
    private val client = OkHttpClient.Builder().callTimeout(4, TimeUnit.SECONDS).dns(object : Dns {
        override fun lookup(hostname: String) = at.ifEmpty { Dns.SYSTEM.lookup(hostname) }
    }).build()

    fun use(r: Resolver, custom: String) {
        val to = if (r == Resolver.Custom) custom.trim().takeIf { it.toHttpUrlOrNull()?.isHttps == true }.orEmpty() else r.url
        if (to == url) return
        at = r.at.map { InetAddress.getByName(it) }; url = to; kept.clear()
    }

    private fun system(hostname: String): List<InetAddress> {
        try { gate.acquire() } catch (_: InterruptedException) { Thread.currentThread().interrupt(); throw UnknownHostException("Interrupted looking up $hostname") }
        try { return Dns.SYSTEM.lookup(hostname) } finally { gate.release() }
    }

    /** One lookup per host at a time, and its answer kept: many posters and an extension's providers ask the same host again and again. */
    private fun remembered(hostname: String, fixedMs: Long, ask: () -> Pair<List<InetAddress>, Long>): List<InetAddress> {
        kept[hostname]?.let { if (it.until > System.currentTimeMillis()) return it.found }
        if (locks.size > 400 || kept.size > 400) { locks.clear(); kept.clear() }
        val lock = locks.computeIfAbsent(hostname) { Any() }
        synchronized(lock) {
            kept[hostname]?.let { if (it.until > System.currentTimeMillis()) return it.found }
            val (found, ttl) = ask()
            if (found.isEmpty()) throw UnknownHostException("$hostname isn't known to the secure DNS")
            kept[hostname] = Kept(System.currentTimeMillis() + fixedMs.coerceAtLeast(ttl), found)
            return found
        }
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val to = url.toHttpUrlOrNull()
        // Addresses as they are, and names only this network knows.
        if (to == null || !hostname.contains('.') || hostname.endsWith(".local") || Regex("[0-9.]+|.*:.*").matches(hostname) || hostname == to.host) {
            return remembered(hostname, 120_000) { fourFirst(system(hostname)) to 120_000 }
        }
        return remembered(hostname, 30_000) {
            val four = ask(to.toString(), hostname, 1) ?: return@remembered fourFirst(system(hostname)) to 120_000
            val six = ask(to.toString(), hostname, 28)
            val found = (four.addresses + six?.addresses.orEmpty()).map { InetAddress.getByAddress(hostname, it) }
            if (found.isEmpty()) throw UnknownHostException("$hostname isn't known to the secure DNS")
            found to (four.seconds.coerceIn(30, 3600) * 1000L)
        }
    }
    private fun ask(to: String, host: String, type: Int): DnsAnswer? = try {
        val q = android.util.Base64.encodeToString(dnsQuestion(host, type), android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
        val u = to.toHttpUrlOrNull()!!.newBuilder().setQueryParameter("dns", q).build()
        client.newCall(Request.Builder().url(u).header("Accept", "application/dns-message").build()).execute().use { if (it.isSuccessful) dnsAnswer(it.body.bytes(), type) else null }
    } catch (_: java.io.IOException) { null } catch (_: IllegalArgumentException) { null }
}
