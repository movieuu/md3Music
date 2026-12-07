package com.md3music.md3music

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.File

/**
 * 设置备份插件：MethodChannel "com.md3music.md3music/settings_backup"
 *
 * 只做一件事：把一段文本（设置导出的 JSON）写到**公共下载目录**，
 * 让文件在「卸载 → 换包名重装」之后仍然存在，且任何文件管理器都能拿到。
 *
 * 落点与 ImageSaverPlugin 保持同一套约定：
 * - API 29+（分区存储）：写入 MediaStore.Downloads，RELATIVE_PATH = Download/MD3Music，
 *   **不需要任何运行时权限**；先 IS_PENDING=1 写完再置 0，避免半截文件被扫到；
 *   写失败必须 delete 占位行，否则下载目录会留下 0 字节幽灵条目。
 * - API < 29：直接写 Environment.getExternalStoragePublicDirectory(DOWNLOADS)/MD3Music，
 *   WRITE_EXTERNAL_STORAGE 在 API 28 及以下是安装期权限（清单已声明），无需运行时申请。
 *
 * 为什么不写应用私有目录：`Android/data/<包名>/` 在卸载时会被系统一并删除，
 * 而这次导出的目的正是「卸载旧包之后再导入」。
 *
 * 写文件是重 IO，放子线程执行，结果回主线程回调 Flutter。
 */
class SettingsBackupPlugin(private val context: Context) {

    companion object {
        private const val CHANNEL_NAME = "com.md3music.md3music/settings_backup"
        private const val SUB_DIR = "MD3Music"
        private const val MIME_JSON = "application/json"
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    fun register(engine: FlutterEngine) {
        MethodChannel(engine.dartExecutor.binaryMessenger, CHANNEL_NAME)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "saveText" -> {
                        val fileName = call.argument<String>("fileName")
                        val content = call.argument<String>("content")
                        if (fileName.isNullOrBlank() || content == null) {
                            result.error("bad_args", "fileName 与 content 不能为空", null)
                            return@setMethodCallHandler
                        }
                        Thread {
                            try {
                                val saved = saveText(fileName, content)
                                mainHandler.post { result.success(saved) }
                            } catch (e: Throwable) {
                                mainHandler.post {
                                    result.error(
                                        "save_failed",
                                        e.message ?: e.javaClass.simpleName,
                                        null,
                                    )
                                }
                            }
                        }.start()
                    }

                    else -> result.notImplemented()
                }
            }
    }

    /** 返回给 Dart 的是「用户能看懂、能在文件管理器里找到」的相对路径。 */
    private fun saveText(fileName: String, content: String): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(fileName, content)
        } else {
            saveLegacy(fileName, content)
        }
    }

    /// 调用方已在 [saveText] 里按 SDK_INT 分流；这里显式标注，
    /// 避免 lint 的 NewApi 检查跨方法失效后在 release 构建里报致命错误。
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveViaMediaStore(fileName: String, content: String): String {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, MIME_JSON)
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                "${Environment.DIRECTORY_DOWNLOADS}/$SUB_DIR",
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("无法在下载目录创建文件")
        try {
            val out = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("无法打开输出流")
            out.use { it.write(content.toByteArray(Charsets.UTF_8)) }
            // 写完才允许被其它应用看见，避免导出过程中被读到半截 JSON。
            val done = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(uri, done, null, null)
        } catch (e: Throwable) {
            // 占位行必须清掉，否则下载目录会残留 0 字节的同名文件。
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return "${Environment.DIRECTORY_DOWNLOADS}/$SUB_DIR/$fileName"
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(fileName: String, content: String): String {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            SUB_DIR,
        )
        if (!dir.exists() && !dir.mkdirs()) {
            throw IllegalStateException("无法创建目录 ${dir.absolutePath}")
        }
        val file = File(dir, fileName)
        file.writeText(content, Charsets.UTF_8)
        return "${Environment.DIRECTORY_DOWNLOADS}/$SUB_DIR/$fileName"
    }
}
