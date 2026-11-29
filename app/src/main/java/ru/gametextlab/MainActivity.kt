package ru.gametextlab

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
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
        window.statusBarColor = Color.rgb(10, 12, 20)
        window.navigationBarColor = Color.rgb(10, 12, 20)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(16))
            setBackgroundColor(Color.rgb(12, 15, 24))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.gametextlab_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "GameText Lab"
        }, LinearLayout.LayoutParams(dp(76), dp(76)))
        val titleColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        titleColumn.addView(TextView(this).apply {
            text = "GameText Lab"
            textSize = 26f
            setTextColor(Color.WHITE)
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        titleColumn.addView(TextView(this).apply {
            text = "APK PATCHER  •  v0.4.0"
            textSize = 11f
            setTextColor(Color.rgb(69, 215, 231))
            setPadding(0, dp(4), 0, 0)
        })
        header.addView(titleColumn)
        root.addView(header)

        root.addView(TextView(this).apply {
            text = "Локальная очистка игровых APK: профили внедрений, рекламные ссылки и отдельные промо-ресурсы."
            textSize = 14f
            setTextColor(Color.rgb(185, 194, 207))
            setPadding(0, dp(12), 0, dp(16))
        })

        root.addView(Button(this).apply {
            text = "Выбрать APK и запустить очистку"
            isAllCaps = false
            setOnClickListener { openApkPicker() }
        })

        saveButton = Button(this).apply {
            text = "Сохранить пропатченный APK"
            isAllCaps = false
            visibility = View.GONE
            setOnClickListener { openSavePicker() }
        }
        root.addView(saveButton)

        status = TextView(this).apply {
            text = "Выбери исходный APK. Анализ и обработка выполняются на телефоне."
            textSize = 14f
            setTextColor(Color.rgb(226, 231, 241))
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
            putExtra(Intent.EXTRA_TITLE, "GameTextLab-patched.apk")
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
        status.text = "Анализирую APK и проверяю профиль PDALIFE…"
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
                    ".\nПодпись APK проверена после сборки."
                saveButton.visibility = View.VISIBLE

                val pdalife = result.pdalifeReport
                if (pdalife.injectorDetected) {
                    val detail = buildString {
                        if (pdalife.configAssetsRemoved.isNotEmpty()) {
                            append("Удалены конфигурационные ресурсы: ")
                            append(pdalife.configAssetsRemoved.joinToString())
                            append(". ")
                        } else {
                            append("Конфигурационные файлы PDALIFE не найдены. ")
                        }
                        if (pdalife.nativeLibrariesFound.isNotEmpty()) {
                            append("Обнаружена нативная библиотека: ")
                            append(pdalife.nativeLibrariesFound.joinToString())
                            append(". Библиотека сохранена для совместимости с JNI. ")
                        }
                        if (pdalife.applicationComponentFound) {
                            append("В бинарном манифесте найден com.pdalife.PdaApplication; запись сохранена, поскольку её удаление может вызвать UnsatisfiedLinkError.")
                        }
                        append("JNI_OnLoad автоматически не переписывается: без проверки конкретной версии и ABI это может повредить APK.")
                    }
                    addResult("Обнаружен профиль PDALIFE", detail)
                } else {
                    addResult(
                        "Профиль PDALIFE не обнаружен",
                        "Не найдены характерные конфигурационные ресурсы, libPDALIFE.so или компонент PdaApplication."
                    )
                }

                result.modifiedTextFiles.forEach { name ->
                    addResult("Удалены ссылки известных сайтов", name)
                }
                result.removedEntries.forEach { name ->
                    if (!pdalife.configAssetsRemoved.contains(name)) {
                        addResult("Удалён отдельный рекламный медиафайл", name)
                    }
                }
                if (result.removedKnownDistributorLinks == 0 &&
                    result.removedEntries.isEmpty() &&
                    !pdalife.injectorDetected
                ) {
                    addResult(
                        "Совпадения не найдены",
                        "В поддерживаемых текстовых ресурсах и именах файлов не обнаружены известные вставки. DEX, бинарные ресурсы, Unity/Unreal-архивы и серверная реклама пока не изменяются."
                    )
                }
                if (result.possibleLinks > 0) {
                    addResult(
                        "Другие URL оставлены",
                        "Найдено URL в текстовых ресурсах: " + result.possibleLinks +
                            ". Удаляются только домены из списка известных сайтов; прочие ссылки могут быть нужны игре."
                    )
                }
                addResult(
                    "Подпись и установка",
                    "Подпись собранного APK проверена. Она отличается от оригинальной, поэтому установка поверх исходной игры может быть запрещена Android. Сохрани игровые данные и проверь копию до удаления оригинала."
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
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Color.rgb(28, 35, 49))
        }
        card.addView(TextView(this).apply {
            text = heading
            textSize = 14f
            setTextColor(Color.rgb(95, 225, 237))
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        card.addView(TextView(this).apply {
            text = detail
            textSize = 12f
            setTextColor(Color.rgb(198, 207, 222))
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
