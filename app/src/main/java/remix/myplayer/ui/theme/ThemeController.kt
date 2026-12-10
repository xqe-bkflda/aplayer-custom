package remix.myplayer.ui.theme

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import remix.myplayer.data.prefs.ThemePrefs
import remix.myplayer.data.prefs.ThemePrefs.Companion.FOLLOW_SYSTEM
import javax.inject.Inject

val LocalThemeController = compositionLocalOf<ThemeController> {
  error("no controller provide")
}

interface ThemeController {

  val appTheme: AppTheme

  /**
   * 主题的可观察状态。
   * Compose 里必须读它的 .value 才会重组：
   * 以前 ComposeActivity 只写了 `LocalTheme provides themeController.appTheme`，
   * 那是取了一次值快照，改主题不会触发重组，界面看起来就是「开关没用」。
   */
  val themeState: State<AppTheme>

  var dark: String

  var black: Boolean

  fun onSystemThemeChanged(uiMode: Int)

  fun setColoredNaviBar(colored: Boolean)

  fun setPrimary(color: Color)

  fun setSecondary(color: Color)
}

class ThemeControllerImpl @Inject constructor(private val storage: ThemePrefs) : ThemeController {

  init {
    // 启动时跑一次性迁移：老用户存的旧蓝色主调会被替换成新的金色默认值
    storage.migratePrimaryColorOnce()
  }

  private val _currentTheme: MutableState<AppTheme> = mutableStateOf(
    AppTheme(
      primary = Color(storage.primaryColor),
      secondary = Color(storage.secondaryColor),
      theme = storage.resolveTheme(storage.darkTheme, storage.blackTheme),
      coloredNaviBar = storage.coloredNaviBar
    )
  )

  override val appTheme: AppTheme
    get() = _currentTheme.value

  override val themeState: State<AppTheme>
    get() = _currentTheme

  override var dark: String
    get() = storage.darkTheme
    set(value) {
      if (storage.darkTheme == value) {
        return
      }
      storage.darkTheme = value
      _currentTheme.value = _currentTheme.value.copy(
        theme = storage.resolveTheme(value, storage.blackTheme)
      )
    }

  // 注意：这里不能用 backing field 做比较。
  // 以前写的是 `override var black: Boolean = false` + `if (field == value) return`，
  // field 永远是初值 false，于是「从 true 切到 false」会被当成没变化直接 return，
  // 黑色主题就再也关不掉了 —— 表现就是开关怎么拨都是纯黑。
  override var black: Boolean
    get() = storage.blackTheme
    set(value) {
      if (storage.blackTheme == value) {
        return
      }
      storage.blackTheme = value
      _currentTheme.value = _currentTheme.value.copy(
        theme = storage.resolveTheme(storage.darkTheme, value)
      )
    }

  override fun onSystemThemeChanged(uiMode: Int) {
    if (storage.darkTheme != FOLLOW_SYSTEM) {
      return
    }
    val resolved = storage.resolveTheme(storage.darkTheme, storage.blackTheme, uiMode)
    if (_currentTheme.value.theme == resolved) {
      return
    }
    _currentTheme.value = _currentTheme.value.copy(theme = resolved)
  }

  override fun setColoredNaviBar(colored: Boolean) {
    storage.coloredNaviBar = colored
    _currentTheme.value = _currentTheme.value.copy(coloredNaviBar = colored)
  }

  override fun setPrimary(color: Color) {
    storage.primaryColor = color.toArgb()
    _currentTheme.value = _currentTheme.value.copy(primary = color)
  }

  override fun setSecondary(color: Color) {
    storage.secondaryColor = color.toArgb()
    _currentTheme.value = _currentTheme.value.copy(secondary = color)
  }

}
