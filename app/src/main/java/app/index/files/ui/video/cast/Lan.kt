package app.index.files.ui.video.cast

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URL

/**
 * A rede local (Wi-Fi ou cabo) para falar com a TV. Num Wi-Fi sem internet o Android passa a usar
 * os dados móveis como rede padrão, e aí a busca e os comandos sairiam pelo 4G/5G e nunca chegariam
 * à TV. Tudo da projeção vai preso a esta rede, com ou sem internet.
 */
object Lan {
    @Volatile private var cached: Network? = null

    /** Wi-Fi (ou cabo) conectado com endereço da rede local; procura de novo a cada chamada. */
    fun network(ctx: Context): Network? {
        val cm = ctx.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        val all = cm.allNetworks.toList()
        fun ok(n: Network, transport: Int): Boolean {
            val caps = cm.getNetworkCapabilities(n) ?: return false
            return caps.hasTransport(transport) && ipv4(cm, n) != null
        }
        val n = all.firstOrNull { ok(it, NetworkCapabilities.TRANSPORT_WIFI) }
            ?: all.firstOrNull { ok(it, NetworkCapabilities.TRANSPORT_ETHERNET) }
        cached = n
        return n
    }

    /** Endereço deste aparelho na rede local (o que a TV usa para buscar o vídeo). */
    fun localIp(ctx: Context): InetAddress? {
        val cm = ctx.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return null
        return network(ctx)?.let { ipv4(cm, it) }
    }

    private fun ipv4(cm: ConnectivityManager, n: Network): InetAddress? =
        cm.getLinkProperties(n)?.linkAddresses?.map { it.address }
            ?.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }

    /** Conexão HTTP pela rede local (a da última busca), não pela rede padrão do Android. */
    fun open(url: String): HttpURLConnection {
        val u = URL(url)
        val n = cached
        return (if (n != null) runCatching { n.openConnection(u) }.getOrNull() ?: u.openConnection() else u.openConnection()) as HttpURLConnection
    }

    /** Prende um socket UDP à rede local (a busca por TVs). */
    fun bind(ctx: Context, sock: java.net.DatagramSocket) {
        network(ctx)?.let { runCatching { it.bindSocket(sock) } }
    }
}
