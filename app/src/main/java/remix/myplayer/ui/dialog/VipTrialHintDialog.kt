package remix.myplayer.ui.dialog

import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import remix.myplayer.data.model.audio.Song
import remix.myplayer.service.playback.MusicStateSource

/**
 * "不再提示"状态存在 NetEasePrefs 同一份 prefs 里，键名与 NetEasePrefs.vipTrialNotified 一致。
 * 这里直接用 SharedPreferences，是为了让对话框不依赖 Hilt 注入，挂在 AppNav 根组合里即可。
 */
object VipTrialHintState {
  private const val PREF = "netease_prefs"
  private const val KEY = "vip_trial_notified"

  fun isDisabled(context: Context): Boolean =
    context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY, false)

  fun setDisabled(context: Context) {
    context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean(KEY, true).apply()
  }
}

private const val VIP_TRIAL_TEXT =
  "为了版权起见，部分VIP歌曲限制为30秒，若想听完整的VIP歌曲，需要先去网易云音乐App看广告领取30分钟的免费听音乐时间，然后划掉本应用的后台即可免费听30分钟的VIP音乐（注意：若不小心下载了VIP音乐原音频，请立刻删除，作者不对这种误操作进行负责）"

/**
 * 听到时长只有 30±10 秒的在线歌曲时弹一次版权提示。
 * 只在播放态真正切到这种歌时弹；同一首歌本进程只提醒一次。
 */
@Composable
fun VipTrialHintDialog() {
  val context = LocalContext.current
  val playbackState by MusicStateSource.playbackUiState.collectAsStateWithLifecycle()
  val dialogState = rememberDialogState()
  val prompted = remember { mutableSetOf<String>() }
  val song = playbackState.song

  LaunchedEffect(song.id, song.title, song.duration) {
    val duration = song.duration
    if (song is Song.Remote && duration in 20_000L..40_000L && !VipTrialHintState.isDisabled(context)) {
      // 用 id + 时长做 key：同一首歌反复点不会重复弹，换歌才会重新提醒
      val key = "${song.id}_${duration}_${song.title}"
      if (prompted.add(key)) dialogState.show()
    }
  }

  if (dialogState.isOpen) {
    AlertDialog(
      onDismissRequest = { dialogState.dismiss() },
      confirmButton = {
        TextButton(onClick = { dialogState.dismiss() }) { Text("关闭") }
      },
      dismissButton = {
        TextButton(onClick = {
          VipTrialHintState.setDisabled(context)
          dialogState.dismiss()
        }) { Text("不再提示") }
      },
      text = {
        Text(text = VIP_TRIAL_TEXT, modifier = Modifier.fillMaxWidth())
      }
    )
  }
}
