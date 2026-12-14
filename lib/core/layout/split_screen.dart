import 'package:material_ui/material_ui.dart';

/// 当前窗口是否被系统分屏（比亚迪车机 3:7 / 7:3）。
///
/// 车机把 App 塞进一块**比整屏窄**的窗口里，Flutter 侧拿到的 `MediaQuery`
/// 只有窗口尺寸，而 `View.display` 恒是整块屏幕 —— 两者宽度不一致即分屏。
///
/// **必须按逻辑像素比**：`DisplayScaleScope` 会把 `MediaQuery.size` 除以
/// 「显示大小」档位、同时把 `devicePixelRatio` 乘上同一系数，所以窗口的
/// 逻辑宽度 = `size.width × (mq.dpr ÷ view.dpr)`。直接拿 `size.width` 与
/// `display.size ÷ view.dpr` 比较，在用户调过显示大小时会恒判为分屏（全屏
/// 也会误命中），这是本函数与早期 `BydBottomClearance._isSplitScreen` 的
/// 关键区别。
///
/// 容差 24dp：窗口管理器给分屏窗口留的边框/圆角远大于这个量级，而全屏下
/// 两者完全相等（差 0）。
bool isSplitScreenWindow(BuildContext context) {
  final mq = MediaQuery.maybeOf(context);
  if (mq == null) return false;
  final view = View.of(context);
  final dpr = view.devicePixelRatio;
  if (dpr <= 0) return false;
  final scale = mq.devicePixelRatio > 0 ? mq.devicePixelRatio / dpr : 1.0;
  final windowWidth = mq.size.width * scale;
  final displayDpr = view.display.devicePixelRatio > 0
      ? view.display.devicePixelRatio
      : dpr;
  final displayWidth = view.display.size.width / displayDpr;
  if (!windowWidth.isFinite || windowWidth <= 0) return false;
  if (displayWidth.isFinite && displayWidth - windowWidth > 24) return true;
  // 兜底：窗口管理器不上报 display 时按宽高比判。车机全屏 16:9 ≈ 1.78，
  // 七分屏 ≈ 1.24、三分屏 ≈ 0.53，都明显小于 1.5。
  final windowHeight = mq.size.height * scale;
  if (windowHeight <= 0) return false;
  return windowWidth / windowHeight < 1.5;
}
