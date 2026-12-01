package io.github.bardielz.fieldsignal.peer

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.LinkAddress
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.*
import java.net.*
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.*

/** Upgrade an already authenticated control channel to a single-use HTTPS CONNECT tunnel.
 * Callers retain ownership of the control streams. Both peers commit the route before using it. */
object WifiPeer {
    private const val SETUP_MS = 5000
    private const val ALIAS = "fieldsignal-peer-tls-ec-v1"
    private data class Link(val network: Network, val address: LinkAddress)
    private fun link(context: Context): Link? {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val network = cm.activeNetwork ?: return null
        if (cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return null
        val address = cm.getLinkProperties(network)?.linkAddresses?.firstOrNull { it.address is Inet4Address } ?: return null
        return Link(network, address)
    }

    private fun <T> trySetup(step: String, setup: () -> T): T? = try { setup() }
        catch (error: Exception) {
            android.util.Log.i("PeerTransport", "$step unavailable (${error.javaClass.simpleName})")
            null
        }

    private fun base64(bytes: ByteArray) = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    private fun fingerprint(cert: X509Certificate) = base64(MessageDigest.getInstance("SHA-256").digest(cert.encoded))
    private data class Identity(val tls: SSLContext, val pin: String)

    @Synchronized private fun identity(): Identity {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!keys.containsAlias(ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    // Conscrypt passes its precomputed TLS transcript digest to the EC signer.
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512).build())
                generateKeyPair()
            }
        }
        // Select this identity only; the process may own unrelated private keys.
        val km = object : X509ExtendedKeyManager() {
            override fun chooseServerAlias(type: String?, issuers: Array<out java.security.Principal>?, socket: Socket?) =
                ALIAS.takeIf { type == "EC" }
            override fun getCertificateChain(alias: String?) = keys.getCertificateChain(ALIAS).map { it as X509Certificate }.toTypedArray()
            override fun getPrivateKey(alias: String?) = keys.getKey(ALIAS, null) as java.security.PrivateKey
            override fun chooseClientAlias(t: Array<out String>?, i: Array<out java.security.Principal>?, s: Socket?) = null
            override fun getClientAliases(t: String?, i: Array<out java.security.Principal>?) = null
            override fun getServerAliases(t: String?, i: Array<out java.security.Principal>?) = if (t == "EC") arrayOf(ALIAS) else null
        }
        val tls = SSLContext.getInstance("TLS").apply { init(arrayOf(km), null, null) }
        return Identity(tls, fingerprint(keys.getCertificate(ALIAS) as X509Certificate))
    }

    private fun pinned(pin: String): SSLContext {
        val trust = object : X509TrustManager {
            override fun checkServerTrusted(chain: Array<X509Certificate>, auth: String) {
                if (chain.isEmpty() || fingerprint(chain[0]) != pin) throw CertificateException("Peer certificate mismatch")
            }
            override fun checkClientTrusted(chain: Array<X509Certificate>, auth: String) { throw CertificateException() }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
    }

    private fun headers(socket: Socket): List<String> {
        val lines = mutableListOf<String>()
        val line = StringBuilder()
        val stream = socket.getInputStream()
        repeat(2048) {
            val c = stream.read()
            if (c == -1) throw EOFException()
            if (c == 10) {
                require(line.endsWith("\r"))
                line.setLength(line.length - 1)
                if (line.isEmpty()) return lines
                lines.add(line.toString())
                line.clear()
            } else line.append(c.toChar())
        }
        throw IOException("Oversized CONNECT headers")
    }

    private fun send(socket: Socket, text: String) {
        socket.getOutputStream().apply { write(text.toByteArray(Charsets.US_ASCII)); flush() }
    }

    /** Local setup failures select the original channel. Control I/O failures abort this attempt. */
    private fun stream(socket: SSLSocket): PeerStream = object : PeerStream {
        override fun input() = socket.inputStream
        override fun output() = socket.outputStream
        override fun close() = socket.close()
    }

    fun host(context: Context, input: DataInputStream, output: DataOutputStream, preferWifi: Boolean): PeerStream? {
        val willing = input.readBoolean()
        val local = if (willing && preferWifi) link(context) else null
        val id = local?.let { trySetup("identity") { identity() } }
        val listener = id?.let { trySetup("listen") {
            it.tls.serverSocketFactory.createServerSocket(0, 1, local!!.address.address) as SSLServerSocket
        } }
        if (listener == null) { output.writeBoolean(false); output.flush(); return null }
        listener.use {
            val host = local!!.address.address.hostAddress!!
            val authority = "$host:${it.localPort}"
            val token = base64(ByteArray(32).also(SecureRandom()::nextBytes))
            output.writeBoolean(true)
            output.writeUTF(host); output.writeInt(it.localPort); output.writeUTF(id!!.pin); output.writeUTF(token); output.flush()
            var socket: SSLSocket? = null
            try {
                val ok = trySetup("accept") {
                    it.soTimeout = SETUP_MS
                    val peer = it.accept() as SSLSocket
                    socket = peer
                    peer.soTimeout = SETUP_MS
                    val request = headers(peer)
                    require(request.firstOrNull() == "CONNECT $authority HTTP/1.1" &&
                        "Authorization: Bearer $token" in request)
                    send(peer, "HTTP/1.1 200 Connection Established\r\n\r\n")
                } != null
                val peerOk = input.readBoolean()
                output.writeBoolean(ok && peerOk); output.flush()
                if (ok && peerOk) return stream(requireNotNull(socket).apply { soTimeout = 120_000 }).also { socket = null }
            } finally { socket?.close() }
        }
        return null
    }

    fun join(context: Context, input: DataInputStream, output: DataOutputStream, permitted: Boolean): PeerStream? {
        val local = if (permitted) link(context) else null
        output.writeBoolean(local != null); output.flush()
        if (!input.readBoolean()) return null
        val host = input.readUTF(); val port = input.readInt(); val pin = input.readUTF(); val token = input.readUTF()
        var raw: Socket? = null
        var socket: SSLSocket? = null
        try {
            val ok = trySetup("connect") {
                requireNotNull(local)
                val octets = host.split('.').map { it.toInt() }
                require(octets.size == 4 && octets.all { it in 0..255 } && port in 1..65535)
                val address = InetAddress.getByAddress(octets.map(Int::toByte).toByteArray())
                val onLink = (0 until local.address.prefixLength).all { bit ->
                    val mask = 128 shr (bit % 8)
                    ((address.address[bit / 8].toInt() xor local.address.address.address[bit / 8].toInt()) and mask) == 0
                }
                require(onLink && !address.isLoopbackAddress && !address.isMulticastAddress && !address.isAnyLocalAddress)
                val tcp = local.network.socketFactory.createSocket()
                raw = tcp
                tcp.connect(InetSocketAddress(address, port), SETUP_MS)
                val tls = pinned(pin).socketFactory.createSocket(tcp, host, port, true) as SSLSocket
                socket = tls
                tls.soTimeout = SETUP_MS
                tls.startHandshake()
                send(tls, "CONNECT $host:$port HTTP/1.1\r\nHost: $host:$port\r\nAuthorization: Bearer $token\r\n\r\n")
                require(headers(tls).firstOrNull() == "HTTP/1.1 200 Connection Established")
            } != null
            output.writeBoolean(ok); output.flush()
            val committed = input.readBoolean()
            if (ok && committed) return stream(requireNotNull(socket).apply { soTimeout = 120_000 }).also { socket = null; raw = null }
        } finally { try { socket?.close() } finally { raw?.close() } }
        return null
    }
}
