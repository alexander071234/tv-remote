package com.tvremote.app

import android.content.Context
import android.util.Base64
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight native ADB-over-TCP client that deploys and keeps a persistent
 * app_process input helper alive for ~10ms key injection latency.
 */
class AdbClient(private val context: Context) {

    enum class State {
        DISCONNECTED,
        CONNECTING,
        WAITING_AUTH,
        CONNECTED,
        ERROR
    }

    interface Listener {
        fun onStateChanged(state: State, message: String? = null)
    }

    private val crypto = AdbCrypto(context)
    private var listener: Listener? = null

    private var socket: Socket? = null
    private var input: BufferedInputStream? = null
    private var output: BufferedOutputStream? = null

    private val running = AtomicBoolean(false)
    private val commandQueue = LinkedBlockingQueue<String>()
    private var workerThread: Thread? = null

    @Volatile
    private var currentState: State = State.DISCONNECTED

    fun setListener(l: Listener?) {
        listener = l
        l?.onStateChanged(currentState, null)
    }

    private fun updateState(state: State, msg: String? = null) {
        currentState = state
        listener?.onStateChanged(state, msg)
    }

    fun isConnected(): Boolean = currentState == State.CONNECTED

    @Synchronized
    fun connect(host: String, port: Int = 5555) {
        disconnect()
        running.set(true)
        commandQueue.clear()
        updateState(State.CONNECTING, "연결 중 ($host:$port)...")

        workerThread = Thread({
            try {
                val sock = Socket()
                sock.tcpNoDelay = true
                sock.connect(InetSocketAddress(host, port), 5000)
                sock.soTimeout = 35000
                socket = sock

                val inStream = BufferedInputStream(sock.getInputStream())
                val outStream = BufferedOutputStream(sock.getOutputStream())
                input = inStream
                output = outStream

                // 1. Send CNXN
                writePacket(outStream, CMD_CNXN, ADB_VERSION, MAX_DATA, "host::\u0000".toByteArray())

                var sentPublicKey = false
                var connected = false

                while (running.get() && !connected) {
                    val pkt = readPacket(inStream)
                    when (pkt.command) {
                        CMD_AUTH -> {
                            if (pkt.arg0 == AUTH_TYPE_TOKEN) {
                                if (!sentPublicKey) {
                                    val sig = crypto.signToken(pkt.payload)
                                    writePacket(outStream, CMD_AUTH, AUTH_TYPE_SIGNATURE, 0, sig)
                                    sentPublicKey = true
                                } else {
                                    updateState(State.WAITING_AUTH, "TV 화면에서 '디버깅 허용'을 눌러주세요")
                                    val pubPayload = crypto.getAdbPublicKeyPayload()
                                    writePacket(outStream, CMD_AUTH, AUTH_TYPE_RSAPUBLICKEY, 0, pubPayload)
                                }
                            }
                        }
                        CMD_CNXN -> connected = true
                        else -> throw IOException("Unexpected ADB command: 0x${pkt.command.toString(16)}")
                    }
                }

                if (!running.get()) return@Thread

                // 2. Open persistent shell stream
                val localId = 1
                writePacket(outStream, CMD_OPEN, localId, 0, "shell:\u0000".toByteArray())

                var remoteId = 0
                while (running.get() && remoteId == 0) {
                    val pkt = readPacket(inStream)
                    if (pkt.command == CMD_OKAY && pkt.arg1 == localId) {
                        remoteId = pkt.arg0
                    } else if (pkt.command == CMD_CLSE) {
                        throw IOException("Shell stream closed by TV")
                    }
                }

                if (!running.get()) return@Thread

                sock.soTimeout = 0

                val readyLatch = CountDownLatch(1)

                // Reader thread drains shell output & detects helper READY
                val readerThread = Thread({
                    val lineBuf = StringBuilder()
                    try {
                        while (running.get()) {
                            val pkt = readPacket(inStream)
                            when (pkt.command) {
                                CMD_WRTE -> {
                                    writePacket(outStream, CMD_OKAY, localId, remoteId, ByteArray(0))
                                    if (readyLatch.count > 0) {
                                        lineBuf.append(String(pkt.payload, Charsets.UTF_8))
                                        if (lineBuf.contains("READY")) {
                                            readyLatch.countDown()
                                        }
                                    }
                                }
                                CMD_CLSE -> {
                                    running.set(false)
                                    readyLatch.countDown()
                                    break
                                }
                            }
                        }
                    } catch (_: Exception) {
                        readyLatch.countDown()
                        if (running.get()) {
                            running.set(false)
                            updateState(State.DISCONNECTED, "연결이 끊어졌습니다")
                        }
                    }
                }, "AdbReader")
                readerThread.isDaemon = true
                readerThread.start()

                // 3. Deploy helper jar (if needed) and launch persistent app_process
                val helperBytes = context.assets.open("tvremote_helper.jar").use { it.readBytes() }
                val helperB64 = Base64.encodeToString(helperBytes, Base64.NO_WRAP)
                val bootstrapCmd =
                    "[ \"\$(wc -c < /data/local/tmp/tvremote_helper.jar 2>/dev/null)\" = \"${helperBytes.size}\" ] || " +
                        "echo '$helperB64' | base64 -d > /data/local/tmp/tvremote_helper.jar\n" +
                        "CLASSPATH=/data/local/tmp/tvremote_helper.jar exec app_process /data/local/tmp TvRemoteHelper\n"

                writePacket(outStream, CMD_WRTE, localId, remoteId, bootstrapCmd.toByteArray(Charsets.UTF_8))

                // Wait briefly for helper READY (up to 5s; proceeds even if stdout was buffered)
                readyLatch.await(5, TimeUnit.SECONDS)
                if (!running.get()) return@Thread

                updateState(State.CONNECTED, "연결됨 ($host · 초고속)")

                // 4. Writer loop sends instant 1-line commands to helper stdin
                while (running.get()) {
                    val cmd = commandQueue.poll(500, TimeUnit.MILLISECONDS) ?: continue
                    val bytes = "$cmd\n".toByteArray(Charsets.UTF_8)
                    writePacket(outStream, CMD_WRTE, localId, remoteId, bytes)
                }
            } catch (e: Exception) {
                if (running.get()) {
                    updateState(State.ERROR, e.message ?: "연결 실패")
                }
            } finally {
                closeSocketQuietly()
            }
        }, "AdbWorker")
        workerThread?.isDaemon = true
        workerThread?.start()
    }

    @Synchronized
    fun disconnect() {
        running.set(false)
        commandQueue.clear()
        closeSocketQuietly()
        workerThread?.interrupt()
        workerThread = null
        updateState(State.DISCONNECTED, "연결 해제됨")
    }

    fun sendKey(keyCode: Int) {
        if (!isConnected()) return
        commandQueue.offer("K $keyCode")
    }

    fun shutdownTv() {
        if (!isConnected()) return
        // Runs directly inside TvRemoteHelper: long-press POWER (26), wait 1.5s, then tap OK (23).
        commandQueue.offer("POWEROFF")
    }

    fun sendText(text: String) {
        if (!isConnected() || text.isEmpty()) return
        val escaped = text
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("'", "'\\''")
            .replace(" ", "%s")
        commandQueue.offer("X input text '$escaped'")
    }

    fun launchApp(packageName: String, component: String? = null) {
        if (!isConnected()) return
        val cmd = if (!component.isNullOrBlank()) {
            "am start -n $component >/dev/null 2>&1 || am start -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER -n \$(cmd package resolve-activity --brief -c android.intent.category.LEANBACK_LAUNCHER $packageName | tail -n 1) >/dev/null 2>&1"
        } else {
            "am start -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER -n \$(cmd package resolve-activity --brief -c android.intent.category.LEANBACK_LAUNCHER $packageName | tail -n 1) >/dev/null 2>&1"
        }
        commandQueue.offer("X $cmd")
    }

    private fun closeSocketQuietly() {
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        input = null
        output = null
    }

    private data class AdbPacket(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val payload: ByteArray
    )

    @Synchronized
    private fun writePacket(out: BufferedOutputStream, cmd: Int, arg0: Int, arg1: Int, payload: ByteArray) {
        var crc = 0
        for (b in payload) {
            crc += (b.toInt() and 0xFF)
        }
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(cmd)
        header.putInt(arg0)
        header.putInt(arg1)
        header.putInt(payload.size)
        header.putInt(crc)
        header.putInt(cmd xor -1)
        out.write(header.array())
        if (payload.isNotEmpty()) {
            out.write(payload)
        }
        out.flush()
    }

    private fun readPacket(inStream: BufferedInputStream): AdbPacket {
        val headerBytes = readFully(inStream, 24)
        val buf = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = buf.int
        val arg0 = buf.int
        val arg1 = buf.int
        val len = buf.int
        buf.int // crc
        buf.int // magic

        val payload = if (len > 0) readFully(inStream, len) else ByteArray(0)
        return AdbPacket(cmd, arg0, arg1, payload)
    }

    private fun readFully(inStream: BufferedInputStream, len: Int): ByteArray {
        val data = ByteArray(len)
        var offset = 0
        while (offset < len) {
            val read = inStream.read(data, offset, len - offset)
            if (read == -1) throw EOFException("ADB stream closed")
            offset += read
        }
        return data
    }

    companion object {
        private const val ADB_VERSION = 0x01000000
        private const val MAX_DATA = 262144

        private const val CMD_CNXN = 0x4e584e43
        private const val CMD_AUTH = 0x48545541
        private const val CMD_OPEN = 0x4e45504f
        private const val CMD_OKAY = 0x59414b4f
        private const val CMD_CLSE = 0x45534c43
        private const val CMD_WRTE = 0x45545257

        private const val AUTH_TYPE_TOKEN = 1
        private const val AUTH_TYPE_SIGNATURE = 2
        private const val AUTH_TYPE_RSAPUBLICKEY = 3
    }
}
