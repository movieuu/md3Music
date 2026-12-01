package com.md3music.md3music

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast

/**
 * 比亚迪小迪语音入口。
 *
 * 覆盖两条已实车验证的通道：
 * - `com.byd.action.AUTOVOICE_*`：点播 / 随机播 / 打开音乐，歌名与歌手在
 *   BYD 自定义 EXTRA 里；
 * - `cn.kuwo.kwmusicauto.action.MEDIA_BUTTON`：`EXTRA=MEDIA_NEXT/MEDIA_PRE/
 *   MEDIA_PLAY/MEDIA_PAUSE/MEDIA_PLAY_PAUSE`，语音“上一首/下一首/播放/暂停”
 *   走这条。系统 `android.intent.action.MEDIA_BUTTON` 仍由 [MediaButtonReceiver]
 *   按 KeyEvent 处理，两个接收器不重复监听同一个 action。
 *
 * 每条指令都顺手补一次注册（lx-music-Byd 的做法）：车机重启 / 清数据后
 * 第三方音乐表会丢，补注册能自愈。
 */
class BydVoiceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        BydVoiceBridge.register(context.applicationContext)
        Log.d(TAG, "receive action=$action")

        when (action) {
            BydVoiceBridge.ACTION_SEARCH,
            BydVoiceBridge.ACTION_SEARCH_PLUS -> {
                val keyword = clean(intent.getStringExtra(BydVoiceBridge.EXTRA_KEYWORDS))
                val tags = clean(intent.getStringExtra(BydVoiceBridge.EXTRA_TAGS))
                val artist = clean(intent.getStringExtra(BydVoiceBridge.EXTRA_ARTIST))
                val word = keyword.ifEmpty { tags }
                val query = when {
                    word.isEmpty() -> artist
                    artist.isEmpty() -> word
                    else -> "$artist $word"
                }
                if (query.isEmpty()) {
                    BydVoiceBridge.openAndContinue(context.applicationContext)
                } else {
                    toast(context, "语音点歌：$query")
                    BydVoiceBridge.playFromSearch(context.applicationContext, query)
                }
                return
            }

            BydVoiceBridge.ACTION_PLAY_RANDOM,
            BydVoiceBridge.ACTION_PLAY_FAVORITE,
            BydVoiceBridge.ACTION_PLAY_LATELY,
            BydVoiceBridge.ACTION_PLAY_DOWNLOAD,
            BydVoiceBridge.ACTION_RECOMMEND,
            BydVoiceBridge.ACTION_JUMP_TO,
            BydVoiceBridge.ACTION_KUWO_START_APP,
            BydVoiceBridge.ACTION_KUWO_JUMP -> {
                // MD3Music 是在线曲库，没有本地“收藏/下载/最近”分类；
                // 与 lx-music-Byd 一致，统一按“打开并继续播放”处理。
                BydVoiceBridge.openAndContinue(context.applicationContext)
                return
            }

            BydVoiceBridge.ACTION_KUWO_MEDIA_BUTTON -> {
                val cmd = BydVoiceBridge.mapKuwoCommand(
                    intent.getStringExtra(BydVoiceBridge.EXTRA_KUWO_COMMAND),
                )
                Log.d(
                    TAG,
                    "kuwo media button raw=" +
                        intent.getStringExtra(BydVoiceBridge.EXTRA_KUWO_COMMAND) +
                        " cmd=$cmd",
                )
                when (cmd) {
                    null -> Unit
                    "toggle" -> BydVoiceBridge.togglePlay(context.applicationContext)
                    else -> BydVoiceBridge.sendCommand(context.applicationContext, cmd)
                }
            }
        }
    }

    /** 去掉“播放/来一首/我想听”等口语前缀，与参考项目保持同一口径。 */
    private fun clean(raw: String?): String {
        var s = raw?.trim().orEmpty()
        val prefixes = listOf(
            "给我播放", "播放一下", "我想听", "来一首", "放一首", "播放",
            "来首", "放首", "想听", "听听", "来听",
        )
        for (prefix in prefixes) {
            if (s.startsWith(prefix)) {
                s = s.removePrefix(prefix).trim()
                break
            }
        }
        for (prefix in listOf("play ", "play:", "song ", "search ")) {
            if (s.startsWith(prefix, ignoreCase = true)) {
                s = s.substring(prefix.length).trim()
                break
            }
        }
        return s
    }

    private fun toast(context: Context, message: String) {
        try {
            Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
            // 车机上 Toast 偶发被系统限制，绝不影响语音指令本身。
        }
    }

    companion object {
        private const val TAG = "BydVoiceReceiver"
    }
}
