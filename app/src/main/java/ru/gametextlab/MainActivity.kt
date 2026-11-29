package ru.gametextlab

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var results: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(20))
            setBackgroundColor(Color.rgb(17, 20, 27))
        }
        root.addView(TextView(this).apply {
            text = "GameText Lab"
            textSize = 28f
            setTextColor(Color.WHITE)
        })
        root.addView(TextView(this).apply {
            text = "Android-лаборатория русификации и очистки игровых ресурсов"
            textSize = 14f
            setTextColor(Color.rgb(185, 194, 207))
            setPadding(0, dp(8), 0, dp(20))
        })
        root.addView(Button(this).apply {
            text = "Выбрать APK или ZIP"
            setOnClickListener { openArchivePicker() }
        })
        status = TextView(this).apply {
            text = "Выберите APK/ZIP. Анализ выполняется локально, без загрузки игры в интернет."
            textSize = 14f
            setTextColor(Color.rgb(220, 225, 234))
            setPadding(0, dp(16), 0, dp(12))
        }
        root.addView(status)
        val scroll = ScrollView(this)
        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(results)
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)
    }

    private fun openArchivePicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "application/vnd.android.package-archive",
                "application/zip",
                "application/x-zip-compressed",
                "application/octet-stream"
            ))
        }
        startActivityForResult(intent, REQUEST_OPEN_ARCHIVE)
    }

    @Deprecated("Platform document picker is used to keep the first build dependency-free.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_OPEN_ARCHIVE || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        scan(uri)
    }

    private fun scan(uri: Uri) {
        status.text = "Анализирую архив…"
        results.removeAllViews()
        worker.execute {
            val report = try {
                ArchiveScanner.scan(this, uri)
            } catch (error: Exception) {
                ScanReport(0, 0, emptyList(), error.message ?: error.javaClass.simpleName)
            }
            runOnUiThread {
                if (report.error != null) {
                    status.text = "Не удалось прочитать архив: " + report.error
                    return@runOnUiThread
                }
                status.text = "Проверено файлов: " + report.scannedEntries +
                    ". Частично просмотрено больших файлов: " + report.truncatedEntries +
                    ". Кандидатов: " + report.findings.size +
                    ".\nКаждую находку нужно проверить вручную."
                if (report.findings.isEmpty()) {
                    addResult("Подозрительных вставок не найдено",
                        "Сканер не обнаружил известных признаков рекламы или внешних переходов.")
                } else {
                    report.findings.forEach { finding ->
                        addResult(finding.entryName,
                            finding.category + ": " + finding.reason + "\n" + finding.sample)
                    }
                }
            }
        }
    }

    private fun addResult(heading: String, detail: String) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(Color.rgb(31, 37, 48))
        }
        card.addView(TextView(this).apply {
            text = heading
            textSize = 14f
            setTextColor(Color.WHITE)
        })
        card.addView(TextView(this).apply {
            text = detail
            textSize = 12f
            setTextColor(Color.rgb(190, 200, 214))
            setPadding(0, dp(6), 0, 0)
        })
        results.addView(card, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_OPEN_ARCHIVE = 4201
    }
}
