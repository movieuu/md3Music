package com.md3music.md3music

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * 比亚迪 DiLink「小迪」语音第三方音乐协议桥。
 *
 * 参考 ddMusic / lx-music-Byd 的已验证实现：
 * 1. 注册：`com.byd.action.FUNCTION_UPDATE` 把自己的包名/类型/控制服务写进
 *    小迪的第三方音乐表，之后“下一曲 / 暂停 / 继续播放”才会派发过来；
 * 2. 点播：`com.byd.action.AUTOVOICE_SEARCH[_PLUS]` 携带歌名/歌手槽位，
 *    转给 MD3Music 现成的 `playFromSearch`（搜索 + 打分择优 + 入队）；
 * 3. 播放控制：`cn.kuwo.kwmusicauto.action.MEDIA_BUTTON` 的 `EXTRA` 字符串；
 *    系统 `android.intent.action.MEDIA_BUTTON` 仍由 [MediaButtonReceiver] 处理；
 * 4. 状态上报：`com.byd.action.NOTIFY_AUTOVOICE_CURRENT_STATE`，不上报时
 *    小迪会答“当前应用只支持手动操作”。
 *
 * 所有广播都定向发往 `com.byd.autovoice`，非 BYD 设备上发送失败会被静默吞掉，
 * 不影响其他端行为。
 */
object BydVoiceBridge {
    private const val TAG = "BydVoiceBridge"

    const val ACTION_FUNCTION_UPDATE = "com.byd.action.FUNCTION_UPDATE"
    const val ACTION_NOTIFY_STATE = "com.byd.action.NOTIFY_AUTOVOICE_CURRENT_STATE"
    const val PKG_AUTOVOICE = "com.byd.autovoice"

    const val ACTION_SEARCH = "com.byd.action.AUTOVOICE_SEARCH"
    const val ACTION_SEARCH_PLUS = "com.byd.action.AUTOVOICE_SEARCH_PLUS"
    const val ACTION_PLAY_RANDOM = "com.byd.action.AUTOVOICE_PLAY_RANDOM"
    const val ACTION_PLAY_FAVORITE = "com.byd.action.AUTOVOICE_PLAY_FAVORITE"
    const val ACTION_PLAY_LATELY = "com.byd.action.AUTOVOICE_PLAY_LATELY"
    const val ACTION_PLAY_DOWNLOAD = "com.byd.action.AUTOVOICE_PLAY_DOWNLOAD"
    const val ACTION_RECOMMEND = "com.byd.action.AUTOVOICE_RECOMMEND"
    const val ACTION_JUMP_TO = "com.byd.action.AUTOVOICE_JUMP_TO"

    /** 小迪歌名/歌手槽位字段名（BYD 自己的命名，不是 Android 标准字段）。 */
    const val EXTRA_KEYWORDS = "EXTRA_KEYWORDS_SEARCH"
    const val EXTRA_ARTIST = "EXTRA_ARTIST_SEARCH"
    const val EXTRA_TAGS = "EXTRA_PROGRAM_TAGS"

    /** 酷我车机协议：媒体键动作与命令字段。 */
    const val ACTION_KUWO_MEDIA_BUTTON = "cn.kuwo.kwmusicauto.action.MEDIA_BUTTON"
    const val ACTION_KUWO_START_APP = "cn.kuwo.kwmusicauto.action.STARTAPP"
    const val ACTION_KUWO_JUMP = "cn.kuwo.kwmusicauto.action.JUMP"
    const val EXTRA_KUWO_COMMAND = "EXTRA"

    /**
     * 酷我协议的「播放音乐」家族。
     *
     * 小迪对第三方音乐 App 派发的就是这一套（不是 BYD 自己的 AUTOVOICE_*）：
     * 「播放音乐 / 随便放首歌」实测走 [ACTION_KUWO_PLAY_MUSIC] 或
     * [ACTION_KUWO_RANDOM_PLAY]。这些 action 此前**没有在清单里声明**，广播根本
     * 到不了本进程 —— 表现就是说完完全没反应，连一句提示都没有。
     *
     * 与 lx-music-Byd / ddMusic 的已验证清单取齐（见两者的 VoiceReceiver）。
     */
    const val ACTION_KUWO_PLAY_MUSIC = "cn.kuwo.kwmusicauto.action.PLAY_MUSIC"
    const val ACTION_KUWO_SEARCH_MUSIC = "cn.kuwo.kwmusicauto.action.SEARCH_MUSIC"
    const val ACTION_KUWO_RANDOM_PLAY = "cn.kuwo.kwmusicauto.action.RANDOM_PLAY_MUSIC"
    const val ACTION_KUWO_OPEN_FAVORITE = "cn.kuwo.kwmusicauto.action.OPEN_FAVORITE_MUSIC"
    const val ACTION_KUWO_PLAY_ALL = "cn.kuwo.kwmusicauto.action.vip.PLAY_ALL_MUSIC"
    const val ACTION_KUWO_PLAY_BY_TYPE = "cn.kuwo.kwmusicauto.action.PLAY_MUSIC_BY_TYPE"
    const val ACTION_KUWO_PLAY_INDEX = "cn.kuwo.kwmusicauto.action.PLAY_MUSIC_INDEX"
    const val ACTION_KUWO_PLAY_ALBUM = "cn.kuwo.kwmusicauto.action.PLAY_ALBUM"
    const val ACTION_KUWO_SEARCH_BY_SONGLIST =
        "cn.kuwo.kwmusicauto.action.SEARCH_AND_PLAY_MUSIC_BY_SONGLISTID"

    @Volatile
    private var lastStateKey: String? = null

    /** 小迪播放/暂停切换需要知道当前状态；状态上报时就近缓存。 */
    @Volatile
    var isPlaying: Boolean = false
        private set

    /** 向小迪注册为第三方音乐应用。进程启动 / 亮屏 / 每条语音指令都补一次。 */
    fun register(context: Context) {
        try {
            val intent = Intent(ACTION_FUNCTION_UPDATE).setPackage(PKG_AUTOVOICE)
            intent.putExtra("EXTRA_PACKAGE_NAME", context.packageName)
            intent.putExtra("EXTRA_APPLICATION_TYPE", "MUSIC")
            intent.putExtra("ISCONTROL", "true")
            intent.putExtra(
                "EXTRA_SERVICE_NAME",
                "${context.packageName}/${AudioPlaybackService::class.java.name}",
            )
            context.sendBroadcast(intent)
            Log.d(TAG, "registered: ${context.packageName}")
        } catch (e: Throwable) {
            Log.w(TAG, "register failed", e)
        }
    }

    /**
     * 上报当前播放状态。字段名 `EXTRA_PALY_STATE` 的 PALY 是系统原样拼写，
     * 不能改（ddMusic / lx-music-Byd 实测口径）。
     */
    fun reportState(context: Context, playing: Boolean, title: String?, artist: String?) {
        if (title.isNullOrBlank()) return
        val name = artist.orEmpty()
        val key = "${if (playing) "play" else "pause"}|$title|$name"
        if (key == lastStateKey) return
        lastStateKey = key
        isPlaying = playing
        try {
            val intent = Intent(ACTION_NOTIFY_STATE).setPackage(PKG_AUTOVOICE)
            intent.putExtra("EXTRA_PACKAGE_NAME", context.packageName)
            intent.putExtra("EXTRA_PALY_STATE", if (playing) 1 else 0)
            intent.putExtra("EXTRA_PROGRAM_NAME", title)
            intent.putExtra("EXTRA_PROGRAM_TAGS", name)
            intent.putExtra("EXTRA_APPLICATION_TYPE", 1)
            context.sendBroadcast(intent)
            Log.d(TAG, "reported: $key")
        } catch (e: Throwable) {
            Log.w(TAG, "report failed", e)
        }
    }

    /** 语音点播：交给 Dart 的 VoiceSearchBridge 搜索并起播。 */
    fun playFromSearch(context: Context, query: String) {
        val keyword = query.trim().takeIf { it.isNotEmpty() } ?: return
        startService(context, AudioPlaybackService.ACTION_PLAY_FROM_SEARCH) {
            putExtra(AudioPlaybackService.EXTRA_SEARCH_QUERY, keyword)
        }
    }

    /** 播放控制：复用线控媒体键的统一命令队列（含冷启动 headless 引擎）。 */
    fun sendCommand(context: Context, command: String) {
        startService(context, AudioPlaybackService.ACTION_MEDIA_BUTTON) {
            putExtra(AudioPlaybackService.EXTRA_MEDIA_COMMAND, command)
            putExtra(AudioPlaybackService.EXTRA_WAKE_ORIGIN, "car")
        }
    }

    /** “播放/暂停”切换：用状态上报缓存决定目标动作。 */
    fun togglePlay(context: Context) {
        sendCommand(context, if (isPlaying) "pause" else "play")
    }

    /** 小迪的“打开音乐”类指令：拉起 App 并恢复播放，不打断当前曲目。 */
    fun openAndContinue(context: Context) {
        sendCommand(context, "play")
    }

    /**
     * 「播放音乐 / 随便放首歌」：没有具体目标，交给 Dart 决定。
     *
     * 不能直接复用 [openAndContinue]：那条只发 `play`，Dart 侧落到 `resume()`，
     * 空队列上作用在空音源上，表现是「说了完全没反应」。这条走 `playRandom`，
     * 没歌时会从发现电台随便起播一首。
     */
    fun playRandom(context: Context) {
        sendCommand(context, "playRandom")
    }

    /** 把酷我协议 MEDIA_BUTTON 的 EXTRA 映射为本项目的媒体命令。 */
    fun mapKuwoCommand(raw: String?): String? = when (raw?.trim()?.uppercase()) {
        "MEDIA_NEXT" -> "next"
        "MEDIA_PRE", "MEDIA_PREVIOUS" -> "previous"
        "MEDIA_PLAY" -> "play"
        "MEDIA_PAUSE" -> "pause"
        "MEDIA_PLAY_PAUSE" -> "toggle"
        else -> null
    }

    private inline fun startService(
        context: Context,
        action: String,
        crossinline configure: Intent.() -> Unit,
    ) {
        val intent = Intent(context, AudioPlaybackService::class.java).apply {
            this.action = action
            configure()
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        } catch (e: Throwable) {
            // Android 10+ 后台广播拉前台服务偶发被拒；不能让语音广播崩掉进程。
            Log.w(TAG, "start service failed: $action", e)
        }
    }
}
