package com.md3music.md3music

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import org.json.JSONObject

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
        // 小迪的槽位名与取值都不可靠（同一句话可能落到 SEARCH、PLAY_RANDOM 或
        // RECOMMEND）。真机上判断「指令到没到、带了什么」只能靠这一行，所以原样打全。
        intent.extras?.keySet()?.forEach { key ->
            Log.d(TAG, "  extra[$key] = ${intent.extras?.get(key)}")
        }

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
                // 「播放音乐 / 随便放首歌」这类没有具体目标的说法，小迪有时会直接塞进
                // 点播槽位。拿去搜索只会搜不到、静默失败——按随机播放处理。
                if (query.isEmpty() || isGenericMusicRequest(query)) {
                    Log.d(TAG, "generic music request: $query → playRandom")
                    toast(context, "语音：随便放首歌")
                    BydVoiceBridge.playRandom(context.applicationContext)
                } else {
                    toast(context, "语音点歌：$query")
                    BydVoiceBridge.playFromSearch(context.applicationContext, query)
                }
                return
            }

            // 「播放音乐 / 随便放首歌」：没有具体目标，Dart 侧决定续播还是起播推荐。
            BydVoiceBridge.ACTION_PLAY_RANDOM,
            BydVoiceBridge.ACTION_RECOMMEND -> {
                Log.d(TAG, "playRandom action=$action")
                toast(context, "语音：随便放首歌")
                BydVoiceBridge.playRandom(context.applicationContext)
                return
            }

            BydVoiceBridge.ACTION_PLAY_FAVORITE,
            BydVoiceBridge.ACTION_PLAY_LATELY,
            BydVoiceBridge.ACTION_PLAY_DOWNLOAD,
            BydVoiceBridge.ACTION_JUMP_TO,
            BydVoiceBridge.ACTION_KUWO_START_APP,
            BydVoiceBridge.ACTION_KUWO_JUMP -> {
                // MD3Music 是在线曲库，没有本地“收藏/下载/最近”分类；
                // 与 lx-music-Byd 一致，统一按“打开并继续播放”处理。
                BydVoiceBridge.openAndContinue(context.applicationContext)
                return
            }

            // 酷我协议的「播放音乐」家族：小迪对第三方音乐 App 派的就是这一套。
            // 有具体目标（歌名/歌手/专辑名）就搜索点播，没有就随便放一首。
            BydVoiceBridge.ACTION_KUWO_PLAY_MUSIC,
            BydVoiceBridge.ACTION_KUWO_SEARCH_MUSIC,
            BydVoiceBridge.ACTION_KUWO_PLAY_BY_TYPE,
            BydVoiceBridge.ACTION_KUWO_PLAY_INDEX,
            BydVoiceBridge.ACTION_KUWO_PLAY_ALBUM,
            BydVoiceBridge.ACTION_KUWO_SEARCH_BY_SONGLIST -> {
                val query = kuwoQuery(intent)
                Log.d(TAG, "kuwo play action=$action query=$query")
                if (query.isEmpty() || isGenericMusicRequest(query)) {
                    toast(context, "语音：随便放首歌")
                    BydVoiceBridge.playRandom(context.applicationContext)
                } else {
                    toast(context, "语音点歌：$query")
                    BydVoiceBridge.playFromSearch(context.applicationContext, query)
                }
                return
            }

            // 明确没有具体目标的：随机播 / 我的喜欢 / 播放全部。
            BydVoiceBridge.ACTION_KUWO_RANDOM_PLAY,
            BydVoiceBridge.ACTION_KUWO_OPEN_FAVORITE,
            BydVoiceBridge.ACTION_KUWO_PLAY_ALL -> {
                Log.d(TAG, "kuwo random-ish action=$action")
                toast(context, "语音：随便放首歌")
                BydVoiceBridge.playRandom(context.applicationContext)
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

            // ===== 通用控制通道（2026-12-07 补）=====
            // 换包名之后小迪改用这两条派发控制指令；此前没声明，指令到不了本进程。
            BydVoiceBridge.ACTION_COMMON_CONTROL -> {
                handleControl(
                    context,
                    intent.getStringExtra(BydVoiceBridge.EXTRA_COMMON_CONTROL_METHOD),
                    intent.getStringExtra(BydVoiceBridge.EXTRA_COMMON_CONTROL_PARAM),
                )
                return
            }

            BydVoiceBridge.ACTION_COMMON_OPERATION -> {
                handleControl(
                    context,
                    intent.getStringExtra(BydVoiceBridge.EXTRA_COMMON_OPERATION_METHOD),
                    intent.getStringExtra(BydVoiceBridge.EXTRA_COMMON_OPERATION_PARAM),
                )
                return
            }

            // 「下一首 / 切歌」：SKIP_TITLE 是「跳过这首歌」，SKIP_END 是「跳到结尾」，
            // 两者对小迪的语义都是切下一首（与 luna 一致）。
            BydVoiceBridge.ACTION_SKIP_TITLE,
            BydVoiceBridge.ACTION_SKIP_END -> {
                BydVoiceBridge.sendCommand(context.applicationContext, "next")
                BydVoiceBridge.replyResult(context.applicationContext, action)
                return
            }

            BydVoiceBridge.ACTION_FORWARD -> {
                BydVoiceBridge.sendCommand(context.applicationContext, "seekForward")
                BydVoiceBridge.replyResult(context.applicationContext, action)
                return
            }

            BydVoiceBridge.ACTION_REVERSE -> {
                BydVoiceBridge.sendCommand(context.applicationContext, "seekBack")
                BydVoiceBridge.replyResult(context.applicationContext, action)
                return
            }

            // 播放模式（顺序 / 随机 / 单曲）：本项目的循环模式没有对应的语音命令，
            // 先只回执、不动状态 —— 回执能保住小迪的指令通道，比静默失败好。
            BydVoiceBridge.ACTION_PLAY_MODE -> {
                BydVoiceBridge.replyResult(context.applicationContext, action)
                return
            }

            // 注册声明动作：onReceive 开头已经补过一次 FUNCTION_UPDATE，
            // 这里只需要回执，让 小迪 知道我们收到了。
            BydVoiceBridge.ACTION_MEDIA_REGISTER,
            BydVoiceBridge.ACTION_CONTROLLER_REG -> {
                BydVoiceBridge.replyResult(context.applicationContext, action)
                return
            }
        }
    }

    /**
     * 通用控制通道的指令解析。
     *
     * 小迪把「下一首 / 暂停 / 继续播放 / 播放某首歌」塞进 method，细节放 param
     * （多数情况是一段 JSON，偶尔是纯字符串）。字段名与取值都不稳定——同一句
     * 话在不同车机版本上会落到 operation / action / command / cmd …，所以先
     * 归一化再按关键字匹配，匹配不上才退回去看 param 里有没有歌名。
     */
    private fun handleControl(context: Context, method: String?, param: String?) {
        val app = context.applicationContext
        val raw = method?.trim().orEmpty()
        val op = normalize(raw)
        val keyword = keywordFromParam(param)
        Log.d(TAG, "common control method=$raw op=$op keyword=$keyword")

        when {
            // 「播放pause」这类必须先判，否则会被下面的 "play" 吞掉。
            op.contains("playpause") || op.contains("toggle") ->
                BydVoiceBridge.togglePlay(app)

            op.contains("pause") || op.contains("stop") ->
                BydVoiceBridge.sendCommand(app, "pause")

            op.contains("next") || op.contains("skip") ->
                BydVoiceBridge.sendCommand(app, "next")

            op.contains("pre") || op.contains("last") ->
                BydVoiceBridge.sendCommand(app, "previous")

            op.contains("forward") ->
                BydVoiceBridge.sendCommand(app, "seekForward")

            op.contains("rewind") || op.contains("backward") || op.contains("reverse") ->
                BydVoiceBridge.sendCommand(app, "seekBack")

            op.contains("random") || op.contains("shuffle") ->
                BydVoiceBridge.playRandom(app)

            op.contains("favorite") || op.contains("like") || op.contains("collect") ->
                BydVoiceBridge.playRandom(app)

            op.contains("search") || op.contains("query") ->
                if (keyword.isEmpty()) BydVoiceBridge.playRandom(app)
                else searchOrPlay(app, keyword)

            op.contains("play") || op.contains("resume") || op.contains("continue") ->
                if (keyword.isEmpty()) BydVoiceBridge.playRandom(app)
                else searchOrPlay(app, keyword)

            // method 完全认不出来，但 param 里带了歌名：当成点播。
            keyword.isNotEmpty() -> searchOrPlay(app, keyword)

            else -> BydVoiceBridge.sendCommand(app, "play")
        }
        // 每条通用指令都回执，缺了它小迪会把应用判成「不响应」并停发后续指令。
        BydVoiceBridge.replyResult(app, raw)
    }

    private fun searchOrPlay(app: Context, query: String) {
        if (isGenericMusicRequest(query)) BydVoiceBridge.playRandom(app)
        else BydVoiceBridge.playFromSearch(app, query)
    }

    /**
     * 从 param 里抠「要播什么」。
     *
     * 支持两种形态：JSON（按 [QUERY_KEYS] / [SINGER_KEYS] 取第一个非空字段，
     * 歌名与歌手都有时拼成「歌手 歌名」）与纯字符串（先剥口语前缀；若整串仍是
     * 命令词如 `MEDIA_NEXT`，当作没有歌名丢弃，避免搜出一首不相干的歌）。
     */
    private fun keywordFromParam(param: String?): String {
        val raw = param?.trim().orEmpty()
        if (raw.isEmpty() || raw == "null") return ""
        if (raw.startsWith("{")) {
            return try {
                val json = JSONObject(raw)
                val word = clean(firstJsonString(json, QUERY_KEYS))
                val artist = clean(firstJsonString(json, SINGER_KEYS))
                when {
                    word.isEmpty() -> artist
                    artist.isEmpty() -> word
                    else -> "$artist $word"
                }
            } catch (_: Throwable) {
                ""
            }
        }
        val cleaned = clean(raw)
        return if (normalize(cleaned) in KNOWN_OPERATIONS) "" else cleaned
    }

    private fun firstJsonString(json: JSONObject, keys: Array<String>): String {
        for (key in keys) {
            val value = json.optString(key, "").trim()
            if (value.isNotEmpty()) return value
        }
        return ""
    }

    /** 归一化成小写紧凑串，并剥掉 `MEDIA_` 前缀（MEDIA_NEXT → next）。 */
    private fun normalize(raw: String): String =
        raw.lowercase()
            .replace(Regex("[^a-z0-9]"), "")
            .removePrefix("media")

    /**
     * 从酷我协议广播里取「要播什么」。
     *
     * 字段名不统一（同一句话在不同车机版本上会落到 keyword / songname / title …），
     * 按固定候选表取第一个非空值；歌名与歌手都有时拼成「歌手 歌名」，与 BYD 点播
     * 槽位那条路径同一口径。
     *
     * 刻意不做 lx-music 那种「任意非系统字符串兜底」：这套协议里 `EXTRA` 之类的
     * 字段可能是命令词（MEDIA_NEXT），误当歌名会搜出一首不相干的歌。
     */
    private fun kuwoQuery(intent: Intent): String {
        val word = clean(firstString(intent, QUERY_KEYS))
        val artist = clean(firstString(intent, SINGER_KEYS))
        return when {
            word.isEmpty() -> artist
            artist.isEmpty() -> word
            else -> "$artist $word"
        }
    }

    private fun firstString(intent: Intent, keys: Array<String>): String {
        val extras = intent.extras ?: return ""
        for (key in keys) {
            val raw = extras.get(key)
            if (raw is String && raw.trim().isNotEmpty()) return raw.trim()
        }
        return ""
    }

    /**
     * 是不是「随便放首歌」这类没有具体目标的说法。
     *
     * 判据是**整句**落在 [GENERIC_MUSIC_WORDS] 里（`clean` 已经剥掉「播放 / 来一首」
     * 这类前缀），不做包含匹配：歌名里带「音乐」「随机」的歌不能被误吞。真遇到同名
     * 的歌（比如《音乐》），退化成随机播放也只是放了别的歌，比搜不到静默失败好。
     */
    private fun isGenericMusicRequest(query: String): Boolean {
        val w = query.trim().lowercase()
        return w.isEmpty() || w in GENERIC_MUSIC_WORDS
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

        /**
         * 「随便放首歌」的整句白名单（`clean` 之后的小写形态）。
         *
         * 小迪实测会给到这些值：直接把「音乐」「歌」当歌名，或者把整句「随便放首歌」
         * 塞进 keyword。它们在曲库里都没有对得上的目标，搜索只会静默失败。
         */
        private val GENERIC_MUSIC_WORDS = setOf(
            "音乐", "歌曲", "歌", "歌儿", "听歌", "放歌",
            "随便", "随便放首歌", "随便来首歌", "随便听听", "随便听",
            "来点音乐", "放点音乐", "来首歌", "放首歌", "来一首歌", "放一首歌",
            "随机", "随机播放", "推荐", "音乐推荐", "猜你喜欢",
            "music", "some music", "any song", "random", "play music",
        )

        /** 酷我协议里「歌名」可能落的字段名（顺序即优先级）。 */
        private val QUERY_KEYS = arrayOf(
            "keyword", "query", "songname", "songName", "song", "name",
            "value", "content", "key", "search", "title", "word", "searchKey",
        )

        /** 酷我协议里「歌手」可能落的字段名。 */
        private val SINGER_KEYS = arrayOf(
            "singer", "singerName", "singername", "singer_name", "singers",
            "artist", "artistName", "artist_name", "artists",
        )

        /**
         * 通用控制通道里「纯字符串 param」可能出现的命令词（归一化之后）。
         *
         * 命中的一律当作「没有歌名」处理：`MEDIA_NEXT` 这种串拿去搜索会搜出
         * 一首不相干的歌，比不播更糟。
         */
        private val KNOWN_OPERATIONS = setOf(
            "next", "pre", "prev", "previous", "last", "skip", "skiptitle", "skipend",
            "play", "pause", "stop", "resume", "continue", "playpause", "toggle",
            "forward", "rewind", "backward", "reverse",
            "random", "shuffle", "favorite", "like", "collect",
            "search", "query", "playmusic",
        )
    }
}
