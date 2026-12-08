package com.fnosari.bluetoothhid.connectivity.hid

/**
 * Sends HID reports one by one from a single worker thread, with a fixed
 * delay between reports so the Bluetooth link never drops any.
 *
 * Two lanes: pointer (mouse/consumer, sent first, mouse moves coalesced) and
 * keyboard jobs (FIFO, progress, cancel). Whatever ends a job early, the
 * queue sends an all-keys-up report so no key stays held on the host.
 *
 * @param sender sends one report, returns false when the stack refused it.
 * @param delayMs pause after each report.
 */
class HIDReportQueue(private val sender: ReportSender, @Volatile var delayMs: Long = 10L) {

    companion object {
        private const val THREAD_NAME = "HIDReportQueue"
        const val MAX_RETRIES = 3
    }

    fun interface ReportSender {
        fun send(report: HIDReport): Boolean
    }

    interface JobListener {
        fun onProgress(sent: Int, total: Int) {}
        fun onFinished(result: JobResult)
    }

    sealed class JobResult {
        data object Completed : JobResult()
        data object Cancelled : JobResult()
        data class Failed(val sentReports: Int) : JobResult()
    }

    private class Job(val reports: List<HIDReport.Keyboard>, val listener: JobListener?) {
        var index = 0
    }

    private val lock = Object()
    private val pointer = ArrayDeque<HIDReport>()
    private val jobs = ArrayDeque<Job>()
    private var cancelRequested = false
    private var failRequested = false
    private var stopped = false
    private var running = false
    private var idle = false   // worker parked with nothing to send
    private var thread: Thread? = null

    val isBusy: Boolean get() = synchronized(lock) { jobs.isNotEmpty() }

    fun start() {
        synchronized(lock) {
            if (running) return
            running = true
        }
        thread = Thread(::loop, THREAD_NAME).apply { isDaemon = true; start() }
    }

    fun stop() {
        synchronized(lock) {
            running = false
            stopped = true
            lock.notifyAll()
        }
        thread?.join(1000)
        thread = null
    }

    fun submit(report: HIDReport) {
        synchronized(lock) {
            val last = pointer.lastOrNull()
            if (report is HIDReport.Mouse && last is HIDReport.Mouse && last.buttons == report.buttons) {
                val merged = HIDReport.Mouse(
                    last.buttons,
                    last.dx + report.dx,
                    last.dy + report.dy,
                    last.wheel + report.wheel,
                    last.pan + report.pan
                )
                if (listOf(merged.dx, merged.dy, merged.wheel, merged.pan).all { it in -127..127 }) {
                    pointer.removeLast()
                    pointer.addLast(merged)
                } else {
                    pointer.addLast(report)
                }
            } else {
                pointer.addLast(report)
            }
            lock.notifyAll()
        }
    }

    fun submitJob(reports: List<HIDReport.Keyboard>, listener: JobListener? = null) {
        if (reports.isEmpty()) {
            listener?.onFinished(JobResult.Completed)
            return
        }
        val accepted = synchronized(lock) {
            if (!stopped) {
                jobs.addLast(Job(reports, listener))
                lock.notifyAll()
            }
            !stopped
        }
        if (!accepted) listener?.onFinished(JobResult.Cancelled)
    }

    /** Ends queued jobs as if the link failed: head job gets [JobResult.Failed]. */
    fun failJobs() {
        synchronized(lock) {
            if (jobs.isNotEmpty()) failRequested = true
            lock.notifyAll()
        }
    }

    /**
     * Waits until the worker has nothing left to send and no send in flight (e.g. the
     * all-keys-up after [cancelJobs] went out). False on timeout or when not running.
     */
    fun awaitIdle(timeoutMs: Long): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        synchronized(lock) {
            while (running) {
                if (idle && pointer.isEmpty() && jobs.isEmpty()) return true
                val left = (deadline - System.nanoTime()) / 1_000_000
                if (left <= 0) return false
                lock.wait(left)
            }
            return false
        }
    }

    fun cancelJobs() {
        synchronized(lock) {
            if (jobs.isNotEmpty()) cancelRequested = true
            lock.notifyAll()
        }
    }

    private fun loop() {
        while (true) {
            var report: HIDReport? = null
            var job: Job? = null
            var cancelled: List<Job> = emptyList()
            var failed = false

            synchronized(lock) {
                if (pointer.isEmpty() && jobs.isEmpty()) {
                    idle = true
                    lock.notifyAll()
                }
                while (running && pointer.isEmpty() && jobs.isEmpty()) lock.wait()
                idle = false
                if (!running) return
                if (jobs.isNotEmpty() && (cancelRequested || failRequested)) {
                    failed = failRequested
                    cancelled = jobs.toList()
                    jobs.clear()
                    cancelRequested = false
                    failRequested = false
                } else if (pointer.isNotEmpty()) {
                    report = pointer.removeFirst()
                } else {
                    job = jobs.first()
                    report = job.reports[job.index]
                }
            }

            if (cancelled.isNotEmpty()) {
                sendWithRetry(HIDReport.Keyboard.RELEASE)
                cancelled.forEachIndexed { i, j ->
                    j.listener?.onFinished(if (failed && i == 0) JobResult.Failed(j.index) else JobResult.Cancelled)
                }
                continue
            }

            val ok = sendWithRetry(report!!)
            val current = job
            if (current == null) {
                pause()
                continue
            }

            if (!ok) {
                val others = synchronized(lock) {
                    val all = jobs.toList()
                    jobs.clear()
                    cancelRequested = false
                    failRequested = false
                    all.filter { it !== current }
                }
                current.listener?.onFinished(JobResult.Failed(current.index))
                others.forEach { it.listener?.onFinished(JobResult.Cancelled) }
                sendWithRetry(HIDReport.Keyboard.RELEASE)
                continue
            }

            current.index++
            current.listener?.onProgress(current.index, current.reports.size)
            if (current.index == current.reports.size) {
                synchronized(lock) {
                    jobs.removeFirst()
                    // A cancel/fail aimed at the job that just completed must not hit the next one.
                    if (jobs.isEmpty()) {
                        cancelRequested = false
                        failRequested = false
                    }
                }
                current.listener?.onFinished(JobResult.Completed)
            }
            pause()
        }
    }

    private fun sendWithRetry(report: HIDReport): Boolean {
        for (attempt in 0..MAX_RETRIES) {
            if (sender.send(report)) return true
            if (attempt < MAX_RETRIES && delayMs > 0) Thread.sleep(delayMs * 2)
        }
        return false
    }

    private fun pause() {
        if (delayMs > 0) Thread.sleep(delayMs)
    }
}
