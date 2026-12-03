/// 车机底部 Dock 避让：把系统**没有上报**的那段底部净空补进 `MediaQuery`。
///
/// ## 为什么需要
///
/// 比亚迪车机的底部 Dock 栏是绘在 App 之上的系统悬浮窗，**不产生
/// `WindowInsets`**：`MediaQuery.padding.bottom` 与 `viewPadding.bottom`
/// 都读到 0，`SafeArea` 完全挡不住它。表现是：
/// - 播放页（FullPlayer）底部传输行（上一首 / 播放 / 下一首）被 Dock 压住；
/// - 首页常驻迷你播放条贴底，底部一截被吃掉；
/// - 列表滚到最底一行也被盖。
///
/// 而播放页设置里的「横屏隐藏状态栏」打开后 App 进入沉浸态，系统会把这条
/// Dock 一起收起 —— 也就是说 Dock 占的这块区域，语义上就是一段"系统没上报
/// 的底部安全区"。本组件把它补上。
///
/// ## 为什么抬 `padding` 与 `viewPadding` 两条
///
/// 本项目底部净空有两条互不相干的读法，只抬其中一条必然漏一半：
/// - `padding.bottom`：`SafeArea`、`Scaffold` 底栏槽位、`NavigationBar`
///   内部 SafeArea、列表底部滚动余量；
/// - `viewPadding.bottom`：**播放页传输行**（`full_player.dart` 的
///   `viewPadding.bottom + 8`）、首页迷你播放条
///   （`resolveMiniPlayerCornerClearance`）、悬浮胶囊、液态玻璃 Dock 槽位
///   （`glassSystemBottomInset`）。
///
/// 取值一律 `max(系统原值, 避让值)`：Dock 与系统手势条占的是同一块物理区域，
/// 相加会双重留白。
///
/// ## 沉浸态自动让位
///
/// 「横屏隐藏状态栏」/ Zen / 封面流全屏时 Dock 已被系统收起，这段净空不存在，
/// 此时必须原样返回 child，否则播放页底部会多出一条空白。
///
/// ## 生效条件
///
/// 只看「安卓 + 避让高度 > 0」，**不依赖车机识别**：识别失败会让整个功能
/// 静默失效、且无法在界面上分辨，反而更难排查。高度由设置页
/// 「播放 → 屏幕与视频 → 底部 Dock 避让」控制，0 即关闭；
/// 其他平台（Windows / TV）逐像素不变。
library;

import 'dart:io';
import 'dart:math' as math;

import 'package:flutter/foundation.dart';
import 'package:flutter/widgets.dart';
import 'package:provider/provider.dart';

import '../../providers/car_mode_provider.dart';
import '../../utils/landscape_immersive.dart';

class BydBottomClearance extends StatelessWidget {
  const BydBottomClearance({super.key, required this.child});

  final Widget child;

  /// 当前注入的避让高度（逻辑像素），0 = 未启用 / 沉浸态 / 非安卓。
  ///
  /// 为什么需要这个静态量：抬 `MediaQuery.padding` 只对**底锚定**的布局有效
  /// （Scaffold 底栏槽位、`SafeArea`、首页迷你播放条）。播放页左栏是
  /// 「`Align(center)` + 自适应高度的 Column」——**垂直居中、不锚底**，
  /// 加 padding 只会让居中盒变矮，内容不会整体上移到位。那里只能读这个值，
  /// 自己给左栏加一段底部留白（见 `full_player*.dart` 的 `_buildLandscapeLayout`）。
  ///
  /// 由 [build] 在每次构建时刷新：父先构建、子后构建，子读到的一定是本帧的值。
  static double activeClearance = 0;

  /// 沉浸态来源：这三个为 true 时车机 Dock 已被系统收起，不再需要净空。
  ///
  /// 用 `Listenable.merge` 而不是 `context.watch`：它们是全局
  /// `ValueNotifier`，不属于任何 InheritedWidget。
  static final Listenable _immersive = Listenable.merge([
    kPlayerLandscapeImmersiveActive,
    kPlayerZenImmersiveActive,
  ]);

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: _immersive,
      builder: (BuildContext context, Widget? _) {
        final clearance = context.watch<CarModeProvider>().dockClearanceDp;
        // 供「居中布局」自行消费（见 activeClearance 注释）。
        activeClearance = _applies(clearance) ? clearance : 0;
        if (activeClearance <= 0) return child;

        final mq = MediaQuery.of(context);
        final bottom = math.max(mq.padding.bottom, clearance);
        final viewBottom = math.max(mq.viewPadding.bottom, clearance);
        if (bottom == mq.padding.bottom &&
            viewBottom == mq.viewPadding.bottom) {
          return child;
        }
        return MediaQuery(
          data: mq.copyWith(
            padding: mq.padding.copyWith(bottom: bottom),
            viewPadding: mq.viewPadding.copyWith(bottom: viewBottom),
          ),
          child: child,
        );
      },
    );
  }

  bool _applies(double clearance) {
    if (kIsWeb || !Platform.isAndroid) return false;
    if (!clearance.isFinite || clearance <= 0) return false;
    if (kPlayerLandscapeImmersiveActive.value) return false;
    if (kPlayerZenImmersiveActive.value) return false;
    return true;
  }
}
