package ru.gametextlab

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var results: LinearLayout
    private lateinit var saveButton: Button
    private var patchedApk: File? = null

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
            text = "Очистка APK от ссылок APKVision, PDALife и AndroidApplications"
            textSize = 14f
            setTextColor(Color.rgb(185, 194, 207))
            setPadding(0, dp(8), 0, dp(18))
        })
        root.addView(Button(this).apply {
            text = "Выбрать APK и очистить"
            setOnClickListener { openApkPicker() }
        })
        saveButton = Button(this).apply {
            text = "Сохранить пропатченный APK"
            visibility = View.GONE
            setOnClickListener { openSavePicker() }
        }
        root.addView(saveButton)
        status = TextView(this).apply {
            text = "Выберите APK-файл. Обработка выполняется локально."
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

    private fun openApkPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/vnd.android.package-archive"
        }
        startActivityForResult(intent, REQUEST_OPEN_APK)
    }

    private fun openSavePicker() {
        if (patchedApk?.exists() != true) return
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/vnd.android.package-archive"
            putExtra(Intent.EXTRA_TITLE, "GameTextLab-cleaned.apk")
        }
        startActivityForResult(intent, REQUEST_SAVE_APK)
    }

    @Deprecated("The platform document picker is used for Android 8+ compatibility.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQUEST_OPEN_APK -> cleanApk(uri)
            REQUEST_SAVE_APK -> savePatchedApk(uri)
        }
    }

    private fun cleanApk(uri: Uri) {
        patchedApk = null
        saveButton.visibility = View.GONE
        status.text = "Ищу ссылки APKVision, PDALife и AndroidApplications, затем пересобираю APK…"
        results.removeAllViews()
        worker.execute {
            val result = try {
                ApkAutoPatcher.cleanAndSign(this, uri)
            } catch (error: Exception) {
                ApkPatchResult(
                    outputApk = null,
                    removedEntries = emptyList(),
                    ignoredSignatureEntries = 0,
                    possibleLinks = 0,
                    totalEntries = 0,
                    error = error.message ?: error.javaClass.simpleName
                )
            }
            runOnUiThread {
                if (result.error != null || result.outputApk == null) {
                    status.text = "Не удалось собрать APK: " + (result.error ?: "неизвестная ошибка")
                    return@runOnUiThread
                }
                patchedApk = result.outputApk
                status.text = "Готово. Проверено элементов: " + result.totalEntries +
                    ". Удалено ссылок сайтов: " + result.removedKnownDistributorLinks +
                    ". Изменено текстовых файлов: " + result.modifiedTextFiles.size +
                    ". Удалено рекламных медиа: " + result.removedEntries.size +
                    ".\nAPK подписан локальным ключом GameText Lab."
                saveButton.visibility = View.VISIBLE

                result.modifiedTextFiles.forEach { name ->
                    addResult("Удалены ссылки сайтов-распространителей", name)
                }
                result.removedEntries.forEach { name ->
                    addResult("Удалён отдельный рекламный медиафайл", name)
                }
                if (result.removedKnownDistributorLinks == 0 && result.removedEntries.isEmpty()) {
                    addResult(
                        "Точные ссылки не найдены",
                        "В обычных текстовых файлах APK не обнаружены адреса APKVision, PDALife или AndroidApplications. Ссылки в DEX, бинарных ресурсах, Unity/Unreal-файлах и серверные переходы этой версией пока не удаляются."
                    )
                }
                if (result.possibleLinks > 0) {
                    addResult(
                        "Другие URL оставлены",
                        "Найдено URL в текстовых ресурсах: " + result.possibleLinks +
                            ". Удаляются только известные домены распространителей; остальные ссылки могут быть нужны игре."
                    )
                }
                addResult(
                    "Важно перед установкой",
                    "Подпись APK отличается от оригинальной. Сохрани игровые данные: для установки может потребоваться удалить оригинал. Проверь работоспособность пропатченной копии перед удалением резервной копии."
                )
            }
        }
    }

    private fun savePatchedApk(destination: Uri) {
        val source = patchedApk ?: return
        status.text = "Сохраняю готовый APK…"
        worker.execute {
            val error = try {
                contentResolver.openOutputStream(destination, "w")?.use { output ->
                    source.inputStream().use { input -> input.copyTo(output) }
                } ?: error("Не удалось открыть место сохранения")
                null
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            }
            runOnUiThread {
                status.text = if (error == null) {
                    "Пропатченный APK сохранён. Его можно установить через файловый менеджер."
                } else {
                    "Ошибка сохранения APK: " + error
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
        private const val REQUEST_OPEN_APK = 4201
        private const val REQUEST_SAVE_APK = 4202
    }
}
