package com.fnosari.bluetoothhid.connectivity.usb

import com.fnosari.bluetoothhid.connectivity.usb.UsbGadgetScript.Gadget
import com.fnosari.bluetoothhid.connectivity.usb.UsbGadgetScript.RoleResult
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.system.exitProcess

/**
 * Root side of the USB link, started by [UsbHidTransport] as
 * `su -c "CLASSPATH=<apk> app_process /system/bin <this class>"`: a bare JVM, no Context.
 *
 * Sets up the gadget ([UsbGadgetScript]), reads [UsbFrame]s from stdin, writes them
 * to `/dev/hidgN` and answers each with `OK`/`ERR` ([HelperMessage]) on stdout.
 * Stdout carries protocol lines only: [System.out] is pointed at stderr, and [emit]
 * writes to the real stdout.
 *
 * Threads (all but main are daemons): main reads stdin; a watcher polls the UDC
 * state, the Type-C data role and our config links; a reader discards keyboard LED
 * reports; a writer thread does each `write()` with a 1 s timeout; while a timed-out
 * write is still blocked (host not reading, e.g. asleep) later frames get
 * `ERR write timeout` at once, and when it finally completes an all-up report for the
 * same node follows it (the app's own release already failed, so a key-down delivered
 * on resume would otherwise stay pressed).
 * Any throwable on any thread ends the helper through [fail], never past cleanup.
 *
 * Exit: stdin EOF, a bad frame, a stdout write failure (app gone) or a fatal error
 * all go through [finish]/[fail], which run [cleanup] (keys up, role restore,
 * teardown) before exiting; a shutdown hook runs it too. [cleanup] runs once.
 */
object UsbRootHelper {

    private const val TAG = "UsbRootHelper"
    private const val WRITE_TIMEOUT_MS = 1_000L
    private const val POLL_MS = 500L
    private const val ROLE_HINT_AFTER_MS = 10_000L
    private const val SCRIPT_TIMEOUT_MS = 20_000L
    private const val NODE_WAIT_MS = 2_000L
    private const val NODE_POLL_MS = 50L
    private const val CONFIGURED = "configured"

    private data class Nodes(val keyboard: String, val pointer: String)

    private val stdout = FileOutputStream(FileDescriptor.out)
    private val emitLock = Any()
    private val writeLock = Any()
    /** Guards [gadget]/[nodes] changes (re-setup) against [cleanup]. */
    private val lifecycleLock = Any()

    @Volatile private var gadget: Gadget? = null
    @Volatile private var nodes: Nodes? = null
    /** What to restore at cleanup: the first switch we made (see [UsbGadgetScript.mergeRole]). */
    @Volatile private var role: RoleResult = RoleResult.Unavailable
    @Volatile private var stopping = false
    /** A re-setup is removing and recreating our functions: the nodes are going away. */
    @Volatile private var reconfiguring = false
    private var cleaned = false                  // lifecycleLock
    private val writer: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "usb-helper-write").apply { isDaemon = true }
    }
    /** A write that timed out and is still blocked in the kernel; no new write until it ends. */
    private var stuck: Future<*>? = null          // writeLock
    private val budget = RetryBudget(clock = System::currentTimeMillis)
    /** Guards [ledStream] so a close can't race the LED reader opening a node. */
    private val ledLock = Any()
    /** The keyboard node the LED reader has open; closed on cleanup and re-setup. */
    private var ledStream: FileInputStream? = null   // ledLock

    @JvmStatic
    fun main(args: Array<String>) {
        System.setOut(System.err)
        Runtime.getRuntime().addShutdownHook(Thread({ bestEffort("hook") { cleanup() } }, "usb-helper-hook"))
        // An uncaught throwable would make app_process SIGKILL us, skipping cleanup.
        try {
            serve()
        } catch (t: Throwable) {
            log("main: $t")
            fail(UsbError.SETUP_FAILED)
        }
    }

    private fun serve() {
        val (code, out) = runScript(UsbGadgetScript.setup())
        if (code != 0) fail(UsbGadgetScript.exitToError(code))
        gadget = UsbGadgetScript.parseGadget(out) ?: fail(UsbError.SETUP_FAILED)
        role = UsbGadgetScript.parseRole(runScript(UsbGadgetScript.forceDeviceRole()).second)
        nodes = resolveNodes(gadget!!) ?: fail(UsbError.SETUP_FAILED)

        daemon("usb-helper-led") { discardLedReports() }
        daemon("usb-helper-watch") { watch(System.currentTimeMillis()) }
        val ready = nodes!!
        emit(HelperMessage.Ready(ready.keyboard, ready.pointer))

        while (true) {
            val frame = try {
                UsbFrame.read(System.`in`)
            } catch (e: IOException) {
                log("bad frame, stream lost: $e")
                emit(HelperMessage.Err("bad frame"))
                finish(1)
            } ?: finish(0)
            if (stopping || reconfiguring) {
                emit(HelperMessage.Err("gadget busy"))
                continue
            }
            val routed = UsbReportRouter.route(frame)
            val current = nodes ?: finish(1)
            val path = if (routed.node == UsbNode.KEYBOARD) current.keyboard else current.pointer
            val error = write(path, routed.bytes, UsbReportRouter.release(routed).bytes)
            emit(if (error == null) HelperMessage.Ok else HelperMessage.Err(error))
        }
    }

    /** Prints one protocol line on the real stdout; on failure the app is gone: exit. */
    private fun emit(msg: HelperMessage) {
        val ok = synchronized(emitLock) {
            try {
                stdout.write((msg.format() + "\n").toByteArray(Charsets.UTF_8))
                stdout.flush()
                true
            } catch (e: IOException) {
                false
            }
        }
        if (!ok) {
            log("stdout closed")
            finish(1)
        }
    }

    private fun finish(code: Int): Nothing {
        cleanup()
        exitProcess(code)
    }

    private fun fail(error: UsbError): Nothing {
        log("fatal: $error")
        cleanup()
        emit(HelperMessage.Fatal(error))
        exitProcess(1)
    }

    /** Keys up, restore the data role, remove our functions. Runs once; later calls wait for it, then return. */
    private fun cleanup() {
        synchronized(lifecycleLock) {
            if (cleaned) return
            cleaned = true
            stopping = true
            // Skipped (immediate timeout) if a write is stuck; teardown then releases the keys.
            bestEffort("keys up") { nodes?.let { write(it.keyboard, ByteArray(UsbDescriptors.KEYBOARD_REPORT_LENGTH)) } }
            bestEffort("led reader") { closeLedReader() }
            bestEffort("restore role") {
                (role as? RoleResult.Switched)?.let { runScript(UsbGadgetScript.restoreRole(it.portDir, it.previousRole)) }
            }
            bestEffort("teardown") { gadget?.let { runScript(UsbGadgetScript.teardown(it.dir, it.configDir, it.udc)) } }
        }
    }

    /**
     * One `write()` of [bytes] to [path], done on the writer thread; null on success, else the ERR reason.
     * If it times out, [release] (the all-up report for that node) is queued behind it on the
     * writer thread, and the pair counts as the one outstanding write.
     */
    private fun write(path: String, bytes: ByteArray, release: ByteArray? = null): String? = synchronized(writeLock) {
        if (stuck?.isDone == false) return@synchronized "write timeout"
        stuck = null
        val future = writer.submit { writeNode(path, bytes) }
        try {
            future.get(WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            null
        } catch (e: TimeoutException) {
            // cancel() can't unblock a native write; keep it as the one outstanding write.
            // The writer is single-threaded: the release runs once the blocked write returns.
            stuck = if (release == null) future else writer.submit {
                log("blocked write to $path ended, sending all-up")
                try {
                    writeNode(path, release)
                } catch (t: IOException) {
                    log("all-up $path: $t")
                }
            }
            "write timeout"
        } catch (e: ExecutionException) {
            log("write $path: ${e.cause}")
            "write failed"
        } catch (e: InterruptedException) {
            "interrupted"
        }
    }

    /** Opened without CREATE: a missing node must fail, never become a regular file in /dev. */
    private fun writeNode(path: String, bytes: ByteArray) =
        Files.newOutputStream(Paths.get(path), StandardOpenOption.WRITE).use { it.write(bytes) }

    /**
     * Polls the UDC state, the data role and our links: hints / forces the device role
     * while not configured ([RoleWatch]); re-runs setup if the HAL removed our links.
     */
    private fun watch(readyAt: Long) {
        var lastState: String? = null
        val roles = RoleWatch(readyAt, hintAfterMs = ROLE_HINT_AFTER_MS)
        val pacer = ReSetupPacer()
        while (!stopping) {
            Thread.sleep(POLL_MS)
            val g = gadget ?: continue
            val state = readTrimmed("/sys/class/udc/${g.udc}/state")
            if (state != null && state != lastState) {
                lastState = state
                emit(HelperMessage.State(state))
            }
            val configured = state == CONFIGURED
            val action = roles.onPoll(System.currentTimeMillis(), configured, !configured && hostRole())
            if (action.forceDevice) reForceDeviceRole()
            if (action.hint) emit(HelperMessage.RoleHint)
            if (pacer.onPoll(linked(g), System.currentTimeMillis())) reSetup()
        }
    }

    /** True if the first Type-C port with a `data_role` (the one [UsbGadgetScript.forceDeviceRole] uses) is host. */
    private fun hostRole(): Boolean {
        val port = File("/sys/class/typec").listFiles().orEmpty()
            .filter { it.name.startsWith("port") }
            .sortedBy { it.name }
            .firstOrNull { File(it, "data_role").exists() } ?: return false
        return UsbGadgetScript.isHostRole(readTrimmed("${port.path}/data_role") ?: "")
    }

    /** The port turned host after we started (e.g. plugged into another phone): make it device again. */
    private fun reForceDeviceRole() {
        synchronized(lifecycleLock) {
            if (cleaned) return
            val result = UsbGadgetScript.parseRole(runScript(UsbGadgetScript.forceDeviceRole()).second)
            log("data role is host while not configured; forced device: $result")
            role = UsbGadgetScript.mergeRole(role, result)
        }
    }

    private fun reSetup() {
        val ok = synchronized(lifecycleLock) {
            if (cleaned) return
            if (!budget.tryAcquire()) return@synchronized false
            log("links gone, setting up again")
            reconfiguring = true
            closeLedReader()   // the LED reader reopens the new keyboard node once reconfiguring ends
            try {
                val (code, out) = runScript(UsbGadgetScript.setup())
                val g = if (code == 0) UsbGadgetScript.parseGadget(out) else null
                val n = g?.let(::resolveNodes)
                if (g != null) gadget = g
                if (n != null) nodes = n
                log("re-setup exit $code, nodes $n")
                // A failed setup is retried when the pacer allows, within the budget; a
                // successful one whose /dev nodes never appear can't be retried (links exist).
                g == null || n != null
            } finally {
                reconfiguring = false
            }
        }
        if (!ok) fail(UsbError.SETUP_FAILED)
    }

    private fun linked(g: Gadget) = listOf(UsbGadgetScript.FUNC_KBD, UsbGadgetScript.FUNC_PTR)
        .all { Files.isSymbolicLink(Paths.get(g.configDir, it)) }

    private fun resolveNodes(g: Gadget): Nodes? {
        val hidg = File("/sys/class/hidg").listFiles().orEmpty()
            .associate { it.name to (readTrimmed("${it.path}/dev") ?: "") }
        fun node(func: String) = UsbGadgetScript.resolveNode(readTrimmed("${g.dir}/functions/$func/dev") ?: "", hidg)
        val kbd = node(UsbGadgetScript.FUNC_KBD) ?: return null
        val ptr = node(UsbGadgetScript.FUNC_PTR) ?: return null
        // sysfs knows the node before ueventd has created /dev/hidgN.
        val deadline = System.currentTimeMillis() + NODE_WAIT_MS
        while (!(File(kbd).exists() && File(ptr).exists())) {
            if (System.currentTimeMillis() >= deadline) return null
            Thread.sleep(NODE_POLL_MS)
        }
        return Nodes(kbd, ptr)
    }

    /**
     * Reads (and drops) LED output reports so the host never waits on the keyboard node.
     * The open stream is kept in [ledStream] so cleanup and re-setup can close it (which
     * ends a blocked read); the loop then reopens the current node.
     */
    private fun discardLedReports() {
        val buf = ByteArray(64)
        while (!stopping) {
            val s = synchronized(ledLock) {
                val path = nodes?.keyboard
                if (stopping || reconfiguring || path == null) null
                else try {
                    FileInputStream(path).also { ledStream = it }
                } catch (_: IOException) {
                    null
                }
            }
            if (s != null) {
                try {
                    while (!stopping && !reconfiguring && s.read(buf) >= 0) Unit
                } catch (_: IOException) {
                }
                synchronized(ledLock) { if (ledStream === s) ledStream = null }
                try {
                    s.close()
                } catch (_: IOException) {
                }
            }
            Thread.sleep(POLL_MS)
        }
    }

    private fun closeLedReader() {
        synchronized(ledLock) {
            val s = ledStream ?: return
            ledStream = null
            try {
                s.close()
            } catch (_: IOException) {
            }
        }
    }

    /** Runs [script] with `sh -c`; returns exit code (-1 on timeout) and stdout. Its stderr goes to ours. */
    private fun runScript(script: String): Pair<Int, String> {
        val p = try {
            ProcessBuilder("sh", "-c", script).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        } catch (e: IOException) {
            log("sh: $e")
            return -1 to ""
        }
        p.outputStream.close()
        var out = ""
        val reader = daemon("usb-helper-sh") {
            out = try {
                p.inputStream.bufferedReader().readText()
            } catch (_: IOException) {
                ""
            }
        }
        if (!p.waitFor(SCRIPT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
            log("script timed out")
            p.destroyForcibly()
            return -1 to ""
        }
        reader.join(POLL_MS)
        return p.exitValue() to out
    }

    private fun readTrimmed(path: String): String? = try {
        File(path).readText().trim()
    } catch (_: IOException) {
        null
    }

    /** Daemon thread; anything it throws ends the helper through [fail], so cleanup runs. */
    private fun daemon(name: String, body: () -> Unit) = Thread({
        try {
            body()
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            log("$name: $t")
            fail(UsbError.SETUP_FAILED)
        }
    }, name).apply { isDaemon = true; start() }

    private inline fun bestEffort(step: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            log("$step: $t")
        }
    }

    private fun log(msg: String) = System.err.println("$TAG: $msg")
}
