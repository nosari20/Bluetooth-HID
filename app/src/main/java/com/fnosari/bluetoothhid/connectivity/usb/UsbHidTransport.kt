package com.fnosari.bluetoothhid.connectivity.usb

import com.fnosari.bluetoothhid.connectivity.hid.HIDReport
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * App side of the USB link: runs the root helper (via `su`), writes [UsbFrame]s to
 * its stdin and reads [HelperMessage] lines from its stdout.
 *
 * Threads: [send] is called from the report queue's worker thread and blocks until
 * the helper acks (or [ackTimeoutMs]); a reader thread parses stdout; a drain thread
 * reads stderr (helper diagnostics) into [log] so the helper can never block on it. Listener calls go through
 * [callbackExecutor], never after [close], and [Listener.onFatal] fires at most once.
 */
class UsbHidTransport(
    private val command: List<String>,
    private val callbackExecutor: Executor,
    private val listener: Listener,
    private val ackTimeoutMs: Long = 1500,
    private val log: (String) -> Unit = {},
    private val processFactory: (List<String>) -> Process = { ProcessBuilder(it).start() }
) {
    interface Listener {
        fun onReady()
        fun onConfigured(configured: Boolean)   // STATE == "configured" → true, any other state → false; only on change
        fun onRoleHint()
        fun onFatal(error: UsbError)            // at most once per transport
    }

    private val acks = ArrayBlockingQueue<HelperMessage>(ACK_CAPACITY)
    private val sendLock = Any()
    private val started = AtomicBoolean(false)
    private val fatalReported = AtomicBoolean(false)

    @Volatile private var process: Process? = null
    @Volatile private var stdin: OutputStream? = null
    @Volatile private var reader: Thread? = null
    @Volatile private var ready = false
    @Volatile private var dead = false      // stdout ended or FATAL received
    @Volatile private var closed = false

    // Reader thread only.
    private var lastConfigured: Boolean? = null

    fun start() {
        if (closed || !started.compareAndSet(false, true)) return
        val p = try {
            processFactory(command)
        } catch (e: IOException) {
            dead = true
            reportFatal(UsbError.NO_ROOT)
            return
        }
        process = p
        stdin = p.outputStream
        daemon("usb-helper-stderr") { drain(p.errorStream) }.start()
        reader = daemon("usb-helper-reader") { readLoop(p.inputStream) }.also { it.start() }
    }

    /** Writes one frame and waits for the helper's ack. True only on `OK`. */
    fun send(report: HIDReport): Boolean = synchronized(sendLock) {
        if (!ready || dead || closed) return false
        val out = stdin ?: return false
        // Drop acks left over from an earlier frame (e.g. one that timed out) so
        // they can't answer this one. Re-check after clearing: a death signal
        // offered just before the clear would otherwise be lost.
        acks.clear()
        if (dead || closed) return false
        try {
            out.write(UsbFrame.encode(report))
            out.flush()
        } catch (e: IOException) {
            return false
        }
        val ack = try {
            acks.poll(ackTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return false
        }
        ack == HelperMessage.Ok
    }

    /** Closes the helper's stdin, waits ≤ 3 s for it to exit, then destroys it. Idempotent. */
    fun close() {
        if (closed) return
        closed = true
        wakeSender()
        val p = process ?: return
        try {
            stdin?.close()
        } catch (_: IOException) {
        }
        val exited = try {
            p.waitFor(CLOSE_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!exited) p.destroy()
        joinReader(READER_JOIN_MS)
    }

    /** Waits for the reader thread to finish; true if it has (or never started). */
    internal fun joinReader(timeoutMs: Long): Boolean {
        val t = reader ?: return true
        try {
            t.join(timeoutMs)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return !t.isAlive
    }

    private fun readLoop(input: InputStream) {
        try {
            input.bufferedReader(Charsets.UTF_8).use { r ->
                while (true) {
                    val line = r.readLine() ?: break
                    HelperMessage.parse(line.trim())?.let(::handle)   // unknown lines (su noise) dropped
                }
            }
        } catch (_: IOException) {
            // Treated like EOF.
        }
        dead = true
        wakeSender()
        reportFatal(if (ready) UsbError.HELPER_DIED else UsbError.NO_ROOT)
    }

    private fun handle(msg: HelperMessage) {
        when (msg) {
            HelperMessage.Ok, is HelperMessage.Err -> {
                // Full only if the helper acks frames we never sent; drop the oldest.
                while (!acks.offer(msg)) acks.poll()
            }
            is HelperMessage.Ready -> {
                ready = true
                callback { listener.onReady() }
            }
            is HelperMessage.State -> {
                val configured = msg.udcState == "configured"
                if (configured != lastConfigured) {
                    lastConfigured = configured
                    callback { listener.onConfigured(configured) }
                }
            }
            HelperMessage.RoleHint -> callback { listener.onRoleHint() }
            is HelperMessage.Fatal -> {
                dead = true
                wakeSender()
                reportFatal(msg.error)
            }
        }
    }

    private fun reportFatal(error: UsbError) {
        if (closed || !fatalReported.compareAndSet(false, true)) return
        callback { listener.onFatal(error) }
    }

    private fun callback(block: () -> Unit) {
        if (closed) return
        callbackExecutor.execute { if (!closed) block() }
    }

    /** Unblocks a [send] waiting for an ack once no ack can come. */
    private fun wakeSender() {
        acks.clear()
        acks.offer(GONE)
    }

    /** Reads the helper's stderr (its diagnostics) to the end; each non-blank line, cut to [MAX_LOG_LINE], goes to [log]. */
    private fun drain(input: InputStream) {
        try {
            input.bufferedReader(Charsets.UTF_8).use { r ->
                val line = StringBuilder()
                fun flush() {
                    val s = line.toString().trimEnd('\r')
                    line.setLength(0)
                    if (s.isNotBlank()) log(s)
                }
                while (true) {
                    val c = r.read()
                    if (c < 0) break
                    if (c == '\n'.code) flush()
                    else if (line.length < MAX_LOG_LINE) line.append(c.toChar())
                }
                flush()
            }
        } catch (_: IOException) {
        }
    }

    private fun daemon(name: String, body: () -> Unit) = Thread(body, name).apply { isDaemon = true }

    companion object {
        const val HELPER_CLASS = "com.fnosari.bluetoothhid.connectivity.usb.UsbRootHelper"
        fun suCommand(apkPath: String): List<String> =
            listOf("su", "-c", "CLASSPATH=${shQuote(apkPath)} app_process /system/bin $HELPER_CLASS")

        /** Single-quotes [s] for sh: `'` becomes `'\''`. */
        private fun shQuote(s: String) = "'" + s.replace("'", "'\\''") + "'"

        /** Longer helper stderr lines are cut (the rest of the line is dropped). */
        const val MAX_LOG_LINE = 300
        private const val ACK_CAPACITY = 16
        private const val CLOSE_WAIT_MS = 3000L
        private const val READER_JOIN_MS = 1000L
        private val GONE = HelperMessage.Err("transport gone")
    }
}
