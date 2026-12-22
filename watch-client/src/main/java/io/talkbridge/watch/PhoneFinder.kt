package io.talkbridge.watch

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** mDNS 로 휴대폰을 한 번 찾는다. 계속 탐색하면 배터리를 쓰고 구형 펌웨어에서 mdnsd 가 죽기도 해서 매번 짧게 끝낸다. */
class PhoneFinder(private val context: Context) {
    @Volatile private var current: CountDownLatch? = null

    fun stop() { current?.countDown() }

    fun find(timeoutMs: Long): Pair<String, Int>? {
        val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return null
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = wm?.createMulticastLock("talkbridge")?.apply { setReferenceCounted(false) }
        val done = CountDownLatch(1).also { current = it }
        var result: Pair<String, Int>? = null
        var resolving = false
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) { done.countDown() }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceLost(i: NsdServiceInfo) {}
            override fun onServiceFound(i: NsdServiceInfo) {
                if (resolving) return
                resolving = true
                @Suppress("DEPRECATION")
                nsd.resolveService(i, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, e: Int) { done.countDown() }
                    override fun onServiceResolved(i: NsdServiceInfo) {
                        val h = i.host
                        if (h is Inet4Address) result = h.hostAddress!! to i.port
                        done.countDown()
                    }
                })
            }
        }
        return try {
            lock?.acquire()
            nsd.discoverServices("_talkbridge._tcp", NsdManager.PROTOCOL_DNS_SD, l)
            done.await(timeoutMs, TimeUnit.MILLISECONDS)
            result
        } catch (e: RuntimeException) { null      // NSD 를 뺀 커스텀 펌웨어
        } finally {
            try { nsd.stopServiceDiscovery(l) } catch (_: RuntimeException) {}
            try { lock?.release() } catch (_: RuntimeException) {}
        }
    }
}
