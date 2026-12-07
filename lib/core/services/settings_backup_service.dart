import 'dart:convert';
import 'dart:io';

import 'package:file_selector/file_selector.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:intl/intl.dart';
import 'package:package_info_plus/package_info_plus.dart';
import 'package:path_provider/path_provider.dart';

import '../../data/repositories/settings_repository.dart';

/// 设置备份（导出 / 导入）。
///
/// 使用场景：**换包名重装**（如从 `com.netease.cloudmusic.iot` 换成
/// `com.luna.music`）时，Android 会把旧包的数据一并删除，用户辛苦调好的
/// 主题、歌词、均衡器、Dock 避让高度全部归零。这里把「纯设置项」落成一份
/// JSON，重装后读回来即可。
///
/// 边界（刻意为之）：
/// - **不含登录凭据**：账号在 flutter_secure_storage，本来就不在导出范围；
/// - **不含歌单 / 播放队列**：在 sqflite 与 `player_*` 键里，扫码登录后会自动同步；
/// - **不含指向旧私有目录的路径**：字体 / 背景图文件已随卸载消失，导入时跳过。
///
/// 落点：Android 写公共「下载」目录（`Download/MD3Music/`），卸载不会删除；
/// 桌面平台写系统「下载」目录。文件内容是人类可读的 JSON，方便出问题时肉眼核对。
///
/// 读写都走原生通道而不是 `file_selector`：Android 上 picker 返回的是
/// `content://` URI，`File(uri).readAsString()` 必然失败（字体、背景图选择器
/// 也是为此才写了原生实现），所以这里同样由原生读成字符串再回传。
class SettingsBackupService {
  SettingsBackupService._();

  /// 文件头标识：导入时先认这个，避免把随便一个 JSON 灌进 prefs。
  static const String formatTag = 'md3music-settings';

  /// 结构版本。将来字段含义变化时递增，导入端按版本兼容。
  static const int schemaVersion = 1;

  /// 导出（写文件）：SettingsBackupPlugin。
  static const MethodChannel _saveChannel = MethodChannel(
    'com.md3music.md3music/settings_backup',
  );

  /// 导入（选文件 + 读内容）：MainActivity 里的原生 picker。
  static const MethodChannel _pickerChannel = MethodChannel(
    'com.md3music.md3music/settings_backup_picker',
  );

  /// 组装导出用的 JSON 文本（测试可见，不落盘）。
  @visibleForTesting
  static String buildJson({
    required Map<String, Object> settings,
    required String appVersion,
    required String packageName,
    required DateTime exportTime,
  }) {
    final payload = <String, Object?>{
      'format': formatTag,
      'schema': schemaVersion,
      'exportedAt': exportTime.toIso8601String(),
      'appVersion': appVersion,
      'package': packageName,
      'count': settings.length,
      'settings': settings,
    };
    // 缩进输出：出问题时可以直接用文本编辑器看，不必再写工具解析。
    return const JsonEncoder.withIndent('  ').convert(payload);
  }

  /// 导出设置到文件，返回给用户看的落点描述（如 `Download/MD3Music/xxx.json`）。
  static Future<String> exportToFile() async {
    final settings = await SettingsRepository().collectUserSettings();
    String appVersion = 'unknown';
    String packageName = 'unknown';
    try {
      final info = await PackageInfo.fromPlatform();
      appVersion = '${info.version}+${info.buildNumber}';
      packageName = info.packageName;
    } catch (_) {
      // 取不到版本信息不影响导出，只是文件头少两个字段。
    }
    final stamp = DateFormat('yyyyMMdd_HHmm').format(DateTime.now());
    final fileName = 'md3music-settings-$stamp.json';
    final json = buildJson(
      settings: settings,
      appVersion: appVersion,
      packageName: packageName,
      exportTime: DateTime.now(),
    );

    if (!kIsWeb && Platform.isAndroid) {
      final saved = await _saveChannel.invokeMethod<String>('saveText', {
        'fileName': fileName,
        'content': json,
      });
      return saved ?? fileName;
    }

    // 桌面平台：直接写系统「下载」目录，路径对用户可见。
    final dir =
        await getDownloadsDirectory() ??
        await getApplicationDocumentsDirectory();
    final target = File('${dir.path}${Platform.pathSeparator}$fileName');
    await target.parent.create(recursive: true);
    await target.writeAsString(json, flush: true);
    return target.path;
  }

  /// 让用户挑一个导出的 JSON 并读出内容；取消或无法读取返回 null。
  static Future<String?> pickBackupContent() async {
    if (!kIsWeb && Platform.isAndroid) {
      try {
        return await _pickerChannel.invokeMethod<String>('pickFile');
      } catch (_) {
        // 车机可能没有 DocumentsUI：交由调用方提示「文件放哪、怎么再来一次」。
        return null;
      }
    }
    // 桌面平台：file_selector 直接给出真实路径，可以安全 readAsString。
    try {
      final file = await openFile(
        acceptedTypeGroups: const [
          XTypeGroup(label: '设置备份', extensions: ['json']),
        ],
      );
      if (file == null) return null;
      return await file.readAsString();
    } catch (_) {
      return null;
    }
  }

  /// 解析并应用备份，返回实际写入的设置项数量。
  ///
  /// 抛 [FormatException] 表示文件不是本应用导出的备份（或已损坏），
  /// 调用方据此给出「文件不对」的提示，而不是静默成功。
  static Future<int> importFromJson(String raw) async {
    final decoded = _decodeJson(raw);
    if (decoded is! Map) {
      throw const FormatException('备份文件结构不正确');
    }
    if (decoded['format'] != formatTag) {
      throw const FormatException('这不是本应用导出的设置备份');
    }
    final schema = decoded['schema'];
    if (schema is! int || schema > schemaVersion) {
      throw const FormatException('备份文件版本过新，请先升级应用');
    }
    final settings = decoded['settings'];
    if (settings is! Map) {
      throw const FormatException('备份文件缺少 settings 字段');
    }
    final normalized = <String, Object?>{};
    for (final entry in settings.entries) {
      final key = entry.key;
      if (key is String) normalized[key] = entry.value;
    }
    return SettingsRepository().applyUserSettings(normalized);
  }

  /// 解析 JSON；把 dart:convert 的报错统一换成人能看懂的提示。
  static Object? _decodeJson(String raw) {
    try {
      return jsonDecode(raw);
    } on FormatException {
      throw const FormatException('不是合法的 JSON 文件');
    }
  }
}
