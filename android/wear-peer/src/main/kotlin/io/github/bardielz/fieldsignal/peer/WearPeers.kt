package io.github.bardielz.fieldsignal.peer

import android.content.Context
import android.os.SystemClock
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.*
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Blocking calls belong on the transfer worker. Discovery is scoped to the paired application. */
class WearPeers(private val context: Context, private val checkActive: () -> Unit = {}) {
    companion object { fun isChannelFailure(e: Throwable) = e is ChannelIOException }

    private val client get() = Wearable.getChannelClient(context)

    private fun <T> await(task: Task<T>): T {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        while (true) {
            checkActive()
            try { return Tasks.await(task, 500, TimeUnit.MILLISECONDS) }
            catch (e: TimeoutException) { if (SystemClock.elapsedRealtime() >= deadline) throw e }
            catch (e: ExecutionException) { throw PeerConnectionException("Wear peer operation failed", e.cause ?: e) }
        }
    }

    fun capabilities(): Map<String, Set<String>> =
        await(Wearable.getCapabilityClient(context).getAllCapabilities(CapabilityClient.FILTER_REACHABLE))
            .mapValues { entry -> entry.value.nodes.map { it.id }.toSet() }

    fun open(nodeId: String, path: String): PeerChannel {
        val task = client.openChannel(nodeId, path)
        return try { wrap(await(task)) } catch (e: Exception) {
            task.addOnSuccessListener { client.close(it) }
            throw e
        }
    }

    internal fun wrap(channel: ChannelClient.Channel): PeerChannel = object : PeerChannel {
        override val path = channel.path
        override val nodeId = channel.nodeId
        override fun input() = await(client.getInputStream(channel))
        override fun output() = await(client.getOutputStream(channel))
        override fun close() { client.close(channel) }
    }
}

abstract class WearPeerListener : WearableListenerService() {
    final override fun onChannelOpened(channel: ChannelClient.Channel) = onPeerOpened(WearPeers(this).wrap(channel))
    abstract fun onPeerOpened(channel: PeerChannel)
}
