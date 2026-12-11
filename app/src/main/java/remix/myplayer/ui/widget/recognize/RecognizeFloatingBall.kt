package remix.myplayer.ui.widget.recognize

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.hjq.permissions.Permission
import com.hjq.permissions.XXPermissions
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import remix.myplayer.App
import remix.myplayer.R
import remix.myplayer.misc.manager.APlayerActivityManager
import remix.myplayer.request.netease.NetEaseSong
import remix.myplayer.request.netease.SongRecognizer
import remix.myplayer.service.Command
import remix.myplayer.service.MusicService
import remix.myplayer.service.MusicServiceRemote
import remix.myplayer.ui.nav.MessageNotifier
import remix.myplayer.util.MusicUtil
import remix.myplayer.viewmodel.OnlineMusicViewModel
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * 听歌识曲悬浮球（仿网易云）。
 * - 只有在识曲页打开开关、且从识曲页退出到后台时才显示（armed 由识曲页设置）。
 * - 小球贴边；点一下展开深色卡片；卡片内直接完成识曲：继续识曲 → 录音 → 结果 → 播放/红心 → 继续。
 * - 拖动用 rawX/rawY（屏幕绝对坐标），避免乱甩；展开/收起靠 Compose 重组，不删 view 重建。
 * - 不能用 APlayerTheme：它把 context 强转 Activity，悬浮窗是 Application context 会崩。
 */
object RecognizeFloatingBall {

  private const val PREF = "recognize_ball_prefs"
  private const val KEY_ENABLED = "enabled"
  private const val KEY_X = "x"
  private const val KEY_Y = "y"

  private var ballView: View? = null
  private var windowManager: WindowManager? = null
  private var owner: BallLifecycleOwner? = null
  private var activityCount = 0
  private var shown = false

  /** 识曲页可见时为 true；只有它为真，退到后台才显示悬浮球。 */
  var armed = false

  /** 录音期间拉起的透明桥接 Activity，结束时 finish 掉它。 */
  @Volatile
  var bridgeActivity: Activity? = null

  /** 展开状态用 Compose state 驱动重组，绝不重建 view。 */
  val expandedState = mutableStateOf(false)

  private val prefs: SharedPreferences
    get() = App.context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

  var enabled: Boolean
    get() = prefs.getBoolean(KEY_ENABLED, false)
    set(value) {
      prefs.edit().putBoolean(KEY_ENABLED, value).apply()
      if (!value) hide()
    }

  val callbacks = object : Application.ActivityLifecycleCallbacks {
    // 透明桥接 Activity 只是为了让后台录音获准前台权限，用户看不见它。
    // 必须忽略它的启停，否则会把悬浮球 hide 掉 → composition dispose → WebView 销毁 → 指纹失败。
    private fun isBridge(activity: Activity) =
      activity is remix.myplayer.ui.activity.RecognizeBridgeActivity

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {
      if (isBridge(activity)) return
      activityCount++
      if (activityCount == 1) hide() // 回前台：隐藏
    }
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {
      if (isBridge(activity)) return
      if (activityCount > 0) activityCount--
      if (activityCount == 0) showIfNeeded() // 退后台：按需显示
    }
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
  }

  fun showIfNeeded() {
    if (!enabled || !armed || shown || activityCount > 0) return
    val context = App.context
    if (!XXPermissions.isGranted(context, Permission.SYSTEM_ALERT_WINDOW)) return

    val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    windowManager = wm
    val lp = WindowManager.LayoutParams().apply {
      type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
      } else {
        @Suppress("DEPRECATION")
        WindowManager.LayoutParams.TYPE_PHONE
      }
      format = PixelFormat.RGBA_8888
      gravity = Gravity.TOP or Gravity.START
      width = ViewGroup.LayoutParams.WRAP_CONTENT
      height = ViewGroup.LayoutParams.WRAP_CONTENT
      // 只接受贴边的位置；展开态保存过的中间 x 会让球出现在屏幕中央，必须纠正回右侧。
      val screenW = context.resources.displayMetrics.widthPixels
      val rightX = (screenW - dp(context, 56)).toInt()
      val savedX = prefs.getInt(KEY_X, -1)
      x = if (savedX >= 0 && (savedX <= dp(context, 8) || savedX >= screenW - dp(context, 72))) {
        savedX
      } else rightX
      y = prefs.getInt(KEY_Y, -1).takeIf { it >= 0 }
        ?: (context.resources.displayMetrics.heightPixels / 3)
      flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
    }

    val life = BallLifecycleOwner().apply {
      performRestore(null)
      handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
      handleLifecycleEvent(Lifecycle.Event.ON_START)
      handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }
    owner = life

    expandedState.value = false

    val view = ComposeView(context).apply {
      setViewTreeLifecycleOwner(life)
      setViewTreeSavedStateRegistryOwner(life)
      setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
    }
    view.setContent {
      BallContent(
        onCollapse = { setExpanded(false) },
        onClose = { enabled = false },
        onDrag = { dx, dy ->
          lp.x += dx.toInt()
          lp.y += dy.toInt()
          runCatching { wm.updateViewLayout(view, lp) }
        },
        onDragEnd = { finishDrag(view, lp, wm) }
      )
    }
    ballView = view
    wm.addView(view, lp)
    shown = true
  }

  private fun setExpanded(value: Boolean) {
    expandedState.value = value
    reposition(value)
  }

  /** 展开时保证卡片不超出屏幕；收起时贴边。 */
  private fun reposition(expanded: Boolean) {
    val v = ballView ?: return
    val lp = v.layoutParams as? WindowManager.LayoutParams ?: return
    val wm = windowManager ?: return
    val dm = App.context.resources.displayMetrics
    val cardW = dp(App.context, CARD_WIDTH_DP).toInt()
    // 判断贴哪条边只看球的中心（球宽约 52dp），不能用卡片宽度：
    // 球在右侧时 lp.x ≈ 屏宽-56dp，加上半个卡片宽会越过屏宽中点被误判成左侧，
    // 于是展开后 lp.x 被设成 0，卡片就停在屏幕中间 —— 这就是"不贴边"的根因。
    val ballW = dp(App.context, 52).toInt()
    val onRight = lp.x + ballW / 2 > dm.widthPixels / 2
    lp.x = when {
      expanded && onRight -> dm.widthPixels - cardW - dp(App.context, 4).toInt()
      expanded -> dp(App.context, 4).toInt()
      onRight -> dm.widthPixels - dp(App.context, 56).toInt()
      else -> 0
    }
    runCatching { wm.updateViewLayout(v, lp) }
    prefs.edit().putInt(KEY_X, lp.x).apply()
  }

  private fun hide() {
    val view = ballView ?: return
    runCatching { windowManager?.removeView(view) }
    ballView = null
    shown = false
    expandedState.value = false
    owner?.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
    owner?.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
    owner?.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
    owner = null
  }

  private fun dp(context: Context, value: Int): Float =
    value * context.resources.displayMetrics.density

  /** 拖动结束：底部中间 = 关闭；否则贴最近边并保存位置。 */
  private fun finishDrag(view: View, lp: WindowManager.LayoutParams, wm: WindowManager) {
    val context = App.context
    val dm = context.resources.displayMetrics
    val screenW = dm.widthPixels
    val screenH = dm.heightPixels
    if (expandedState.value) {
      // 展开卡片不再强制贴边：以前松手就 reposition(true) 吸到最近边，
      // 稍微往左拖一点就飞到最左边。现在只 clamp 在屏幕内，停在哪就是哪。
      val cardW = dp(context, CARD_WIDTH_DP).toInt()
      val maxX = (screenW - cardW).coerceAtLeast(0)
      val targetX = lp.x.coerceIn(0, maxX)
      ValueAnimator.ofInt(lp.x, targetX).apply {
        duration = 180
        interpolator = DecelerateInterpolator()
        addUpdateListener {
          lp.x = it.animatedValue as Int
          runCatching { wm.updateViewLayout(view, lp) }
        }
        start()
      }
      prefs.edit().putInt(KEY_X, targetX).putInt(KEY_Y, lp.y).apply()
      return
    }
    val inBottom = lp.y > screenH - dp(context, 150)
    val inMiddle = abs(lp.x + view.width / 2f - screenW / 2f) < dp(context, 120)
    if (inBottom && inMiddle) {
      enabled = false // 拖到屏幕底部中间 = 关闭悬浮球
      return
    }
    val viewW = if (view.width > 0) view.width else dp(context, 52).toInt()
    // 贴边留一个中间死区：只有明显靠近左/右边缘（各 22%）才吸附，
    // 中间区域松手就停在原地，不会"靠左一点点就飞到左边"。
    val centerX = lp.x + viewW / 2f
    val targetX = when {
      centerX < screenW * 0.22f -> 0
      centerX > screenW * 0.78f -> screenW - viewW
      else -> lp.x.coerceIn(0, (screenW - viewW).coerceAtLeast(0))
    }
    ValueAnimator.ofInt(lp.x, targetX).apply {
      duration = 220
      interpolator = DecelerateInterpolator()
      addUpdateListener {
        lp.x = it.animatedValue as Int
        runCatching { wm.updateViewLayout(view, lp) }
      }
      start()
    }
    prefs.edit().putInt(KEY_X, targetX).putInt(KEY_Y, lp.y).apply()
  }

  private const val CARD_WIDTH_DP = 230

  private enum class Phase { Idle, Recording, Matching, Done, Failed }

  @OptIn(ExperimentalGlideComposeApi::class)
  @Composable
  private fun BallContent(
    onCollapse: () -> Unit,
    onClose: () -> Unit,
    onDrag: (Float, Float) -> Unit,
    onDragEnd: () -> Unit
  ) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 悬浮窗挂在 Application 上，脱离 ProvideViewModels 的 CompositionLocal 树，
    // 不能用 onlineMusicViewModel（会抛 OnlineMusicViewModel not provided）。
    // 用 ViewModel 的静态全局引用；Activity 未创建过时为 null，此时识曲仍可用，只是红心按钮无效。
    val onlineVM = OnlineMusicViewModel.globalInstance

    var phase by remember { mutableStateOf(Phase.Idle) }
    var progress by remember { mutableStateOf(0f) }
    var elapsed by remember { mutableStateOf(0) }
    var results by remember { mutableStateOf<List<NetEaseSong>>(emptyList()) }
    var message by remember { mutableStateOf("") }
    var likedIds by remember { mutableStateOf(setOf<Long>()) }
    // 红心状态必须从 ViewModel 收集。以前这里是本地空集，导致已收藏歌曲显灰，
    // 一点就调 toggleLike 取消收藏，还触发"取消收藏自动删歌"，把用户的歌删掉。
    LaunchedEffect(onlineVM) {
      onlineVM?.uiState?.collect { likedIds = it.likedIds }
    }
    val stopFlag = remember { AtomicBoolean(false) }

    // WebView 引擎：必须 attach 在视图树里才会跑 JS，浮窗隐藏时随 composition dispose 释放
    val engine = remember(context) { SongRecognizer.Engine(context.applicationContext) }
    DisposableEffect(Unit) { onDispose { engine.release() } }

    // 录音期间每秒刷新「录音中 (Ns)」
    if (phase == Phase.Recording) {
      androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
          delay(1000)
          elapsed = (progress * SongRecognizer.SECONDS).toInt()
          if (phase != Phase.Recording) break
        }
      }
    }

    /** 拉起全透明 Activity 把应用切回前台，让后台麦克风不被系统静音。 */
    fun bringToForegroundForRecording() {
      val appCtx = context.applicationContext
      val intent = Intent(appCtx, remix.myplayer.ui.activity.RecognizeBridgeActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
      }
      runCatching { appCtx.startActivity(intent) }
    }

    /** 结束录音后关掉透明桥接 Activity；如果悬浮球已被关掉就直接隐藏。 */
    fun releaseBridgeActivity() {
      bridgeActivity?.let { act ->
        runCatching { act.finish() }
      }
      bridgeActivity = null
    }

    fun runRecognize() {
      results = emptyList()
      message = ""
      elapsed = 0
      progress = 0f
      stopFlag.set(false)
      val activity = APlayerActivityManager.currentActivity
      if (activity != null && !XXPermissions.isGranted(context, Permission.RECORD_AUDIO)) {
        XXPermissions.with(activity)
          .permission(Permission.RECORD_AUDIO)
          .request { _, all ->
            if (all) runRecognize() else {
              message = "需要麦克风权限"
              phase = Phase.Failed
            }
          }
        return
      }
      // 关键：悬浮球是后台态，Android 14+ 会静音后台麦克风并节流后台 WebView。
      // 拉起全透明桥接 Activity 把应用切回前台，麦克风/JS 回调才正常。
      bringToForegroundForRecording()
      phase = Phase.Recording
      scope.launch {
        try {
          // 等透明 Activity resume、应用真正切回前台后再开麦，避免竞态导致仍被静音
          kotlinx.coroutines.delay(350)
          val pcm = SongRecognizer.record(
            seconds = SongRecognizer.SECONDS,
            onProgress = { progress = it },
            shouldStop = { stopFlag.get() }
          )
          if (pcm == null) {
            message = "录音失败，检查麦克风"
            phase = Phase.Failed
            return@launch
          }
          phase = Phase.Matching
          val fp = engine.fingerprint(pcm)
          if (fp == null) {
            message = "指纹计算失败：${engine.lastError}"
            phase = Phase.Failed
            return@launch
          }
          val songs = SongRecognizer.match(fp)
          if (songs.isEmpty()) {
            message = "没听出来，再试一次"
            phase = Phase.Failed
            return@launch
          }
          results = songs
          songs.forEach { s -> runCatching { onlineVM?.rememberSong(s) } }
          phase = Phase.Done
        } finally {
          // 录音/识别结束（含失败、取消）都把透明桥接关掉，恢复后台悬浮球
          releaseBridgeActivity()
        }
      }
    }

    // 用 Box 把主内容和隐藏引擎载体放在一起，保证 WebView 在收起态也挂载（否则指纹失败）
    Box {
    if (!expandedState.value) {
      // 收起态：紫色小球，点一下展开
      Image(
        painter = painterResource(R.drawable.ic_mic_24dp),
        contentDescription = "听歌识曲",
        modifier = Modifier
          .size(52.dp)
          .clip(RoundedCornerShape(26.dp))
          .background(Color(0xFFBC88FF))
          .clickable(onClick = { setExpanded(true) })
          .pointerInput(Unit) {
            detectDragGestures(onDragEnd = onDragEnd) { _, amount ->
              onDrag(amount.x, amount.y)
            }
          }
          .padding(14.dp)
      )
    } else {
    // 展开态：仿网易云深色卡片
    Column(
      modifier = Modifier
        .width(CARD_WIDTH_DP.dp)
        .clip(RoundedCornerShape(10.dp))
        .background(Color(0xFF2A2D34))
        .pointerInput(Unit) {
          detectDragGestures(onDragEnd = onDragEnd) { _, amount ->
            onDrag(amount.x, amount.y)
          }
        }
        .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
      // 顶栏：左边小球收起，标题，右边 × 关闭
      Row(verticalAlignment = Alignment.CenterVertically) {
        Image(
          painter = painterResource(R.drawable.ic_mic_24dp),
          contentDescription = "收起",
          modifier = Modifier
            .size(30.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(Color(0xFFBC88FF))
            .padding(7.dp)
            .clickable(onClick = onCollapse)
        )
        Spacer(Modifier.width(8.dp))
        Text("听歌识曲", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium,
          modifier = Modifier.weight(1f))
        Box(
          Modifier.size(20.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = onClose),
          contentAlignment = Alignment.Center
        ) {
          Text("×", color = Color(0xFFBBBBBB), fontSize = 15.sp)
        }
      }

      Spacer(Modifier.height(10.dp))

      when (phase) {
        Phase.Idle -> {
          CardTitle("点击开始识曲")
          CardSub("自动识别歌曲播放")
          Spacer(Modifier.height(10.dp))
          RedButton("开始识曲", Modifier.fillMaxWidth()) { runRecognize() }
        }
        Phase.Recording -> {
          CardTitle("录音中 ($elapsed s)")
          CardSub("点击停止识曲")
          Spacer(Modifier.height(10.dp))
          RedButton("停止识曲", Modifier.fillMaxWidth()) { stopFlag.set(true) }
        }
        Phase.Matching -> {
          CardTitle("识别中…")
          CardSub("正在分析并匹配歌曲")
          Spacer(Modifier.height(12.dp))
          Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            androidx.compose.material3.CircularProgressIndicator(
              modifier = Modifier.size(28.dp), color = Color(0xFFFF3B30), strokeWidth = 3.dp
            )
          }
          Spacer(Modifier.height(12.dp))
        }
        Phase.Failed -> {
          CardTitle(message.ifBlank { "没识别出来" })
          CardSub("换个环境再试一次")
          Spacer(Modifier.height(10.dp))
          RedButton("再试一次", Modifier.fillMaxWidth()) { runRecognize() }
        }
        Phase.Done -> {
          if (results.isEmpty()) {
            CardTitle("没识别出来")
            Spacer(Modifier.height(10.dp))
            RedButton("再试一次", Modifier.fillMaxWidth()) { runRecognize() }
          } else {
            CardTitle("识别到 ${results.size} 首")
            // 和识曲页一致，最多展示 4 个结果，每个都能单独播放/收藏
            results.take(4).forEach { song ->
              Spacer(Modifier.height(8.dp))
              Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                  Modifier.size(38.dp).clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF3A3D44)), contentAlignment = Alignment.Center
                ) {
                  val cover = song.al?.picUrl
                  if (!cover.isNullOrBlank()) {
                    GlideImage(
                      model = cover, contentDescription = null,
                      contentScale = ContentScale.Crop,
                      modifier = Modifier.fillMaxWidth().height(38.dp)
                    )
                  } else {
                    Image(
                      painter = painterResource(R.drawable.ic_library_music_24dp),
                      contentDescription = null,
                      modifier = Modifier.size(18.dp).alpha(0.6f)
                    )
                  }
                }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                  Text(song.name.orEmpty(), color = Color.White, fontSize = 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                  Text(song.ar?.joinToString("/") { it.name.orEmpty() }.orEmpty(),
                    color = Color(0xFFBBBBBB), fontSize = 10.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(4.dp))
                // 播放
                Box(
                  Modifier.size(28.dp).clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFFFF3B30))
                    .clickable { if (onlineVM != null) playResult(onlineVM, song) },
                  contentAlignment = Alignment.Center
                ) {
                  Text("▶", color = Color.White, fontSize = 11.sp)
                }
                Spacer(Modifier.width(4.dp))
                // 红心：收藏状态来自 ViewModel，点击只调 toggleLike，不本地乱改
                val liked = song.id in likedIds
                Box(
                  Modifier.size(28.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (liked) Color(0xFFFF3B30) else Color(0xFF3A3D44))
                    .clickable {
                      if (onlineVM != null) onlineVM.toggleLike(song)
                      else MessageNotifier.show("请先打开应用登录网易云")
                    },
                  contentAlignment = Alignment.Center
                ) {
                  Text("♥", color = if (liked) Color.White else Color(0xFFBBBBBB), fontSize = 14.sp)
                }
              }
            }
            Spacer(Modifier.height(10.dp))
            // 已有结果时是"继续识曲"，不是"开始识曲"
            RedButton("继续识曲", Modifier.fillMaxWidth()) { runRecognize() }
          }
        }
      }
    }
    } // 关闭 else（展开态 Column）

    // 隐藏的引擎载体：1x1 透明，仅用于承载 wasm。
    // 必须放在 Box 里、收起/展开两条路径之外，保证任何状态下 WebView 都挂载着。
    Box(Modifier.size(1.dp)) {
      AndroidView(factory = { engine.createView() }, modifier = Modifier.size(1.dp))
    }
    } // 关闭外层 Box
  }

  @Composable
  private fun CardTitle(text: String) {
    Text(text, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
  }

  @Composable
  private fun CardSub(text: String) {
    Text(text, color = Color(0xFFBBBBBB), fontSize = 11.sp)
  }

  @Composable
  private fun RedButton(
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
  ) {
    Box(
      modifier
        .height(34.dp)
        .clip(RoundedCornerShape(17.dp))
        .background(Color(0xFFFF3B30))
        .clickable(onClick = onClick),
      contentAlignment = Alignment.Center
    ) {
      Text(text, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
  }

  private fun playResult(
    onlineVM: remix.myplayer.viewmodel.OnlineMusicViewModel,
    song: NetEaseSong
  ) {
    onlineVM.playNow(listOf(song), 0) { queue ->
      if (queue.isEmpty()) {
        MessageNotifier.show("这首歌暂时没有可用音源")
        return@playNow
      }
      MusicServiceRemote.setPlayQueue(
        queue,
        MusicUtil.makeCmdIntent(Command.PLAY_AT)
          .putExtra(MusicService.EXTRA_POSITION, 0)
      )
    }
  }

  private class BallLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry
      get() = savedStateRegistryController.savedStateRegistry
    fun handleLifecycleEvent(event: Lifecycle.Event) = lifecycleRegistry.handleLifecycleEvent(event)
    fun performRestore(savedState: Bundle?) = savedStateRegistryController.performRestore(savedState)
  }
}
