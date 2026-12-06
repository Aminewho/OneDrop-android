package tn.onedropmusic.app.bench

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Phase 0 spike screen: each button runs one measurement. The log is shown, sent to logcat
 * (tag OneDropBench) and appended to bench-log.txt in the app's files folder, for `adb pull`.
 *
 * It can also be started from the PC: `adb shell am start -n tn.onedropmusic.app/.bench.BenchActivity --es run all`.
 */
class BenchActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var output: TextView
    private lateinit var scroll: ScrollView
    private val logFile by lazy { File(getExternalFilesDir(null), "bench-log.txt") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 48, 24, 24) }
        val demucs = DemucsBench(this, ::log)
        val ytdlp = YtdlpBench(this, ::log).apply {
            verifyCertificates = !intent.getBooleanExtra("insecure_tls", false)
        }
        val video = VideoBench(this, ::log).apply {
            verifyCertificates = !intent.getBooleanExtra("insecure_tls", false)
        }
        val actions = linkedMapOf(
            "Demucs: big cores" to { demucs.run(DemucsBench.Mode.CPU_BIG_CORES) },
            "Demucs: all cores" to { demucs.run(DemucsBench.Mode.CPU_ALL_CORES) },
            "Demucs: XNNPACK" to { demucs.run(DemucsBench.Mode.XNNPACK_BIG_CORES) },
            "Demucs: 2 parts (less memory)" to { demucs.runSplit() },
            "yt-dlp: search + download + decode" to { ytdlp.run() },
            "Video links: Instagram / YouTube (video-urls.txt)" to { video.run() },
            "Player: 4 voices, 75 %, +3" to { player() },
        )
        for ((label, action) in actions) {
            root.addView(Button(this).apply { text = label; setOnClickListener { submit(label, action) } })
        }
        output = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 11f; setTextIsSelectable(true) }
        scroll = ScrollView(this).apply { addView(output) }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        log(DeviceInfo.describe(this))
        when (intent.getStringExtra("run")) {
            "all" -> {
                submit("player") { player() }
                submit("yt-dlp") { ytdlp.run() }
                submit("demucs") { demucs.run(DemucsBench.Mode.CPU_BIG_CORES) }
            }
            "demucs" -> submit("demucs") { demucs.run(DemucsBench.Mode.CPU_BIG_CORES) }
            "demucs-all" -> submit("demucs-all") { demucs.run(DemucsBench.Mode.CPU_ALL_CORES) }
            "xnnpack" -> submit("xnnpack") { demucs.run(DemucsBench.Mode.XNNPACK_BIG_CORES) }
            "demucs-split" -> submit("demucs-split") { demucs.runSplit() }
            "ytdlp" -> submit("yt-dlp") { ytdlp.run() }
            "video" -> submit("video") { video.run() }
            "player" -> submit("player") { player() }
        }
    }

    private fun player() {
        log("— Player —")
        log(NativeBench.playerOffline(60.0, 0.75f, 3f))
        log(NativeBench.playerLive(20.0, 0.75f, 3f))
        log("${DeviceInfo.state(this)}")
    }

    private fun submit(label: String, action: () -> Unit) {
        worker.execute {
            try {
                action()
            } catch (e: Throwable) {
                log("FAILED $label: ${e.javaClass.simpleName}: ${e.message}")
                Log.e(TAG, label, e)
            }
            log("done: $label")
        }
    }

    private fun log(line: String) {
        Log.i(TAG, line)
        val stamped = "${SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())} $line"
        runCatching { logFile.appendText(stamped + "\n") }
        runOnUiThread {
            output.append(stamped + "\n")
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val TAG = "OneDropBench"
    }
}
