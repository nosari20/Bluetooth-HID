package com.fnosari.bluetoothhid.connectivity.usb

import com.fnosari.bluetoothhid.connectivity.hid.HIDReport
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class UsbHidTransportTest {

    /**
     * In-memory byte pipe. Unlike PipedInputStream it does not care which thread
     * wrote or reads, so threads ending can't turn into "write end dead" errors.
     */
    private class Pipe(private val onClose: () -> Unit = {}) {
        private val lock = Object()
        private val buf = ArrayDeque<Int>()
        private var closed = false

        fun close() {
            synchronized(lock) { closed = true; lock.notifyAll() }
        }

        val input: InputStream = object : InputStream() {
            override fun read(): Int = synchronized(lock) {
                while (buf.isEmpty() && !closed) lock.wait()
                if (buf.isEmpty()) -1 else buf.removeFirst()
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                synchronized(lock) {
                    while (buf.isEmpty() && !closed) lock.wait()
                    if (buf.isEmpty()) return -1
                    var n = 0
                    while (n < len && buf.isNotEmpty()) b[off + n++] = buf.removeFirst().toByte()
                    return n
                }
            }

            override fun available(): Int = synchronized(lock) { buf.size }
        }

        val output: OutputStream = object : OutputStream() {
            override fun write(b: Int) = synchronized(lock) {
                if (closed) throw IOException("pipe closed")
                buf.addLast(b and 0xFF)
                lock.notifyAll()
            }

            override fun close() {
                this@Pipe.close()
                onClose()
            }
        }
    }

    private class FakeProcess(
        private val exitOnStdinClose: Boolean = true,
        private val stderr: ByteArray = ByteArray(0),
    ) : Process() {
        val stdout = Pipe()                                   // test → transport
        val stdin = Pipe { if (exitOnStdinClose) exit() }     // transport → test
        private val exited = CountDownLatch(1)
        @Volatile var destroyed = false

        fun line(s: String) = stdout.output.write((s + "\n").toByteArray())
        fun exit() { stdout.close(); exited.countDown() }

        override fun getOutputStream(): OutputStream = stdin.output
        override fun getInputStream(): InputStream = stdout.input
        override fun getErrorStream(): InputStream = ByteArrayInputStream(stderr)
        override fun waitFor(): Int { exited.await(); return 0 }
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = exited.await(timeout, unit)
        override fun exitValue(): Int =
            if (exited.count == 0L) 0 else throw IllegalThreadStateException("running")
        override fun destroy() { destroyed = true; exit() }
    }

    private val events = LinkedBlockingQueue<String>()
    private val listener = object : UsbHidTransport.Listener {
        override fun onReady() { events += "ready" }
        override fun onConfigured(configured: Boolean) { events += "configured:$configured" }
        override fun onRoleHint() { events += "hint" }
        override fun onFatal(error: UsbError) { events += "fatal:$error" }
    }
    private val direct = Executor { it.run() }
    private val sender = Executors.newSingleThreadExecutor()
    private var transport: UsbHidTransport? = null

    @After
    fun tearDown() {
        transport?.close()
        sender.shutdownNow()
    }

    private fun next(): String {
        val e = events.poll(2, TimeUnit.SECONDS)
        assertNotNull("expected an event", e)
        return e!!
    }

    private fun newTransport(fake: FakeProcess, ackTimeoutMs: Long = 1500) =
        UsbHidTransport(listOf("su"), direct, listener, ackTimeoutMs) { fake }.also { transport = it }

    private fun readyTransport(fake: FakeProcess, ackTimeoutMs: Long = 1500): UsbHidTransport {
        val t = newTransport(fake, ackTimeoutMs)
        t.start()
        fake.line("READY /dev/hidg0 /dev/hidg1")
        assertEquals("ready", next())
        return t
    }

    private fun sendAsync(t: UsbHidTransport, r: HIDReport): Future<Boolean> = sender.submit<Boolean> { t.send(r) }

    private val key = HIDReport.Keyboard(2, listOf(4))

    @Test(timeout = 5000)
    fun readyThenConfigured_notifiesInOrder() {
        val fake = FakeProcess()
        readyTransport(fake)
        fake.line("STATE configured")
        assertEquals("configured:true", next())
        fake.line("STATE configured")          // no change → no callback
        fake.line("HINT OTG")
        assertEquals("hint", next())
    }

    @Test(timeout = 5000)
    fun send_writesFrame_andReturnsTrueOnOk() {
        val fake = FakeProcess()
        val t = readyTransport(fake)
        val result = sendAsync(t, key)
        assertArrayEquals(UsbFrame.encode(key), UsbFrame.read(fake.stdin.input))
        fake.line("OK")
        assertTrue(result.get(2, TimeUnit.SECONDS))
    }

    @Test(timeout = 5000)
    fun errAck_returnsFalse() {
        val fake = FakeProcess()
        val t = readyTransport(fake)
        val result = sendAsync(t, key)
        UsbFrame.read(fake.stdin.input)
        fake.line("ERR EPIPE")
        assertFalse(result.get(2, TimeUnit.SECONDS))
    }

    @Test(timeout = 5000)
    fun noAck_timesOutFalse() {
        val fake = FakeProcess()
        val t = readyTransport(fake, ackTimeoutMs = 100)
        val start = System.nanoTime()
        assertFalse(t.send(key))
        assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(90))
    }

    @Test(timeout = 5000)
    fun staleAck_doesNotAnswerNextSend() {
        val fake = FakeProcess()
        val t = readyTransport(fake, ackTimeoutMs = 100)
        assertFalse(t.send(key))                 // times out
        fake.line("OK")                          // late ack for the first frame
        fake.line("STATE configured")            // marker: reader has passed the late OK
        assertEquals("configured:true", next())
        val result = sendAsync(t, key)
        UsbFrame.read(fake.stdin.input)
        UsbFrame.read(fake.stdin.input)
        fake.line("ERR EIO")
        assertFalse(result.get(2, TimeUnit.SECONDS))
    }

    @Test(timeout = 5000)
    fun noiseLines_areIgnored() {
        val fake = FakeProcess()
        val t = newTransport(fake)
        t.start()
        fake.line("Permission denied")
        fake.line("magisk: foo\r")
        fake.line("READY /dev/hidg0 /dev/hidg1\r")
        assertEquals("ready", next())
        repeat(2) {
            val result = sendAsync(t, key)
            UsbFrame.read(fake.stdin.input)
            fake.line("magisk: bar")
            fake.line("OK\r")
            assertTrue(result.get(2, TimeUnit.SECONDS))
        }
        assertTrue(events.isEmpty())
    }

    @Test(timeout = 5000)
    fun stateLineBetweenSendAndAck_doesNotBreakAck() {
        val fake = FakeProcess()
        val t = readyTransport(fake)
        val result = sendAsync(t, key)
        UsbFrame.read(fake.stdin.input)
        fake.line("STATE not attached")
        fake.line("OK")
        assertTrue(result.get(2, TimeUnit.SECONDS))
        assertEquals("configured:false", next())
    }

    @Test(timeout = 5000)
    fun suExitsBeforeReady_reportsNoRoot() {
        val fake = FakeProcess()
        val t = newTransport(fake)
        t.start()
        fake.exit()
        assertEquals("fatal:NO_ROOT", next())
        assertTrue(t.joinReader(2000))
        assertTrue(events.isEmpty())
    }

    @Test(timeout = 5000)
    fun suMissing_reportsNoRoot() {
        val t = UsbHidTransport(listOf("su"), direct, listener) { throw IOException("su: not found") }
            .also { transport = it }
        t.start()
        assertEquals("fatal:NO_ROOT", next())
        assertFalse(t.send(key))
        assertTrue(events.isEmpty())
    }

    @Test(timeout = 5000)
    fun exitAfterReady_reportsHelperDied() {
        val fake = FakeProcess()
        val t = readyTransport(fake)
        fake.exit()
        assertEquals("fatal:HELPER_DIED", next())
        assertTrue(t.joinReader(2000))
        assertTrue(events.isEmpty())
        assertFalse(t.send(key))
    }

    @Test(timeout = 5000)
    fun helperDiesWhileWaitingForAck_sendReturnsFalseQuickly() {
        val fake = FakeProcess()
        val t = readyTransport(fake, ackTimeoutMs = 10_000)
        val result = sendAsync(t, key)
        UsbFrame.read(fake.stdin.input)
        fake.exit()
        assertFalse(result.get(2, TimeUnit.SECONDS))
        assertEquals("fatal:HELPER_DIED", next())
    }

    @Test(timeout = 5000)
    fun fatalLine_reportedOnce_noHelperDiedAfter() {
        val fake = FakeProcess()
        val t = newTransport(fake)
        t.start()
        fake.line("FATAL NO_HID_GADGET")
        fake.exit()
        assertEquals("fatal:NO_HID_GADGET", next())
        assertTrue(t.joinReader(2000))
        assertTrue(events.isEmpty())
    }

    @Test(timeout = 5000)
    fun close_closesStdin_andSuppressesFatal() {
        val fake = FakeProcess()
        val t = readyTransport(fake)
        t.close()
        assertEquals(-1, fake.stdin.input.read())
        assertFalse(fake.destroyed)
        assertTrue(t.joinReader(2000))
        assertTrue(events.isEmpty())
        assertFalse(t.send(key))
    }

    @Test(timeout = 8000)
    fun close_destroysHelperThatIgnoresStdinClose() {
        val fake = FakeProcess(exitOnStdinClose = false)
        val t = readyTransport(fake)
        t.close()
        assertTrue(fake.destroyed)
        assertTrue(t.joinReader(2000))
        assertTrue(events.isEmpty())
    }

    @Test(timeout = 5000)
    fun sendBeforeReady_returnsFalse() {
        val fake = FakeProcess()
        val t = newTransport(fake)
        t.start()
        assertFalse(t.send(key))
        assertEquals(0, fake.stdin.input.available())
    }

    @Test
    fun suCommand_shape() = assertEquals(
        listOf("su", "-c", "CLASSPATH='/data/app/x/base.apk' app_process /system/bin com.fnosari.bluetoothhid.connectivity.usb.UsbRootHelper"),
        UsbHidTransport.suCommand("/data/app/x/base.apk"))

    @Test
    fun suCommand_quotesApkPath() = assertEquals(
        "CLASSPATH='/data/app/a b'\\''c/base.apk' app_process /system/bin ${UsbHidTransport.HELPER_CLASS}",
        UsbHidTransport.suCommand("/data/app/a b'c/base.apk")[2])

    @Test(timeout = 5000)
    fun helperStderr_isLoggedLineByLine_andCapped() {
        val long = "x".repeat(UsbHidTransport.MAX_LOG_LINE + 50)
        val fake = FakeProcess(stderr = "UsbRootHelper: fatal: SETUP_FAILED\r\n\n$long\nlast".toByteArray())
        val logged = LinkedBlockingQueue<String>()
        val t = UsbHidTransport(listOf("su"), direct, listener, log = { logged += it }) { fake }
            .also { transport = it }
        t.start()
        assertEquals("UsbRootHelper: fatal: SETUP_FAILED", logged.poll(2, TimeUnit.SECONDS))
        assertEquals("x".repeat(UsbHidTransport.MAX_LOG_LINE), logged.poll(2, TimeUnit.SECONDS))
        assertEquals("last", logged.poll(2, TimeUnit.SECONDS))
        assertEquals(null, logged.poll(200, TimeUnit.MILLISECONDS))
    }
}
