package remix.myplayer.ui.activity

import android.app.Activity
import android.os.Bundle

/**
 * 听歌识曲悬浮球的透明桥接 Activity。
 *
 * 悬浮球只在 App 退到后台时显示，而 Android 14+ 会静音后台麦克风访问
 * （状态栏不亮麦克风图标），并节流后台 WebView 的 JS 回调 —— 表现就是
 * 识曲页正常、悬浮球录音拿到全 0 数据、指纹报 OOM。
 * 点识曲时拉起这个全透明 Activity，把应用切回前台，麦克风和 WebView 就恢复正常；
 * 它挂在独立任务、不进最近列表，用户完全看不见。录音结束由悬浮球 finish 掉它。
 */
class RecognizeBridgeActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    remix.myplayer.ui.widget.recognize.RecognizeFloatingBall.bridgeActivity = this
  }

  override fun onDestroy() {
    if (remix.myplayer.ui.widget.recognize.RecognizeFloatingBall.bridgeActivity === this) {
      remix.myplayer.ui.widget.recognize.RecognizeFloatingBall.bridgeActivity = null
    }
    super.onDestroy()
  }
}
