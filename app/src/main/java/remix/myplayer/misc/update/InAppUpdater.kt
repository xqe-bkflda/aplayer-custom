package remix.myplayer.misc.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import remix.myplayer.App
import remix.myplayer.R
import remix.myplayer.data.model.github.Release
import remix.myplayer.data.prefs.InAppUpdatePrefs
import remix.myplayer.request.network.GithubApi
import remix.myplayer.ui.nav.MessageNotifier
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class InAppUpdater @Inject constructor(
  @param:ApplicationContext private val context: Context,
  private val inAppUpdatePrefs: InAppUpdatePrefs,
  private val githubApi: GithubApi
) {

  private val workManager by lazy {
    WorkManager.getInstance(context)
  }

  private val notificationManager: NotificationManager by lazy {
    context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
  }

  init {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      createNotificationChannelIfNeed()
    }
  }

  @RequiresApi(Build.VERSION_CODES.O)
  private fun createNotificationChannelIfNeed() {
    val updateNotificationChannel = NotificationChannel(
      UPDATE_NOTIFICATION_CHANNEL_ID,
      context.getString(R.string.update_notification),
      NotificationManager.IMPORTANCE_LOW
    )
    updateNotificationChannel.setShowBadge(false)
    updateNotificationChannel.enableLights(false)
    updateNotificationChannel.enableVibration(false)
    updateNotificationChannel.description =
      context.getString(R.string.update_notification_description)
    notificationManager.createNotificationChannel(updateNotificationChannel)
  }

  fun cancelDownloadWorker() {
    workManager.cancelUniqueWork(UNIQUE_NAME)
  }

  fun startDownloadWorker(release: Release): Flow<WorkInfo?> {
    val json = Json.encodeToString(release)
    val downloadRequest = OneTimeWorkRequestBuilder<DownloadWorker>()
      .setInputData(workDataOf("release" to json))
      .build()

    workManager.enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.REPLACE, downloadRequest)
    return workManager.getWorkInfoByIdFlow(downloadRequest.id)
  }

  suspend fun checkUpdate(force: Boolean): Release? {
    val showToast = force

    if (!force && inAppUpdatePrefs.ignoreForever) {
      return null
    }

    // 只检查自己的二改版仓库。以前写死 rRemix/APlayer，
    // 于是上游发新版本时本应用会弹"发现新版本"，提示用户去升级原版 —— 很莫名其妙。
    val release = try {
      githubApi.fetchLatestRelease(REPO_OWNER, REPO_NAME)
    } catch (e: Exception) {
      Timber.tag(TAG).v("e: $e")
      return null
    }
    Timber.v("assets: ${release.assets?.map { "asset: ${it.name}" }}")

    // 取第一个名称包含normal的
    val asset = release.assets?.run {
      firstOrNull { it.name?.contains("normal", ignoreCase = true) == true }
        ?: firstOrNull()
    }
    if (asset == null) {
      if (showToast) {
        MessageNotifier.show(R.string.no_update)
      }
      return null
    }

    // compare versionCode
    val versionCode = getOnlineVersionCode(release)
    if (versionCode <= getLocalVersionCode()) {
      if (showToast) {
        MessageNotifier.show(R.string.no_update)
      }
      return null
    }

    // ignore this update?
    if (!force && inAppUpdatePrefs.isVersionIgnored(versionCode)) {
      return null
    }

    // check args
    if (asset.size < 0 || asset.browser_download_url.isNullOrEmpty()) {
      if (showToast) {
        MessageNotifier.show("illegal args")
      }
      return null
    }

    return release
  }

  fun ignoreVersion(versionCode: Int) {
    inAppUpdatePrefs.setIgnoreVersion(versionCode, true)
  }

  fun ignoreForever() {
    inAppUpdatePrefs.ignoreForever = true
  }

  private fun getLocalVersionCode(): Int {
    var versionCode = 0
    try {
      versionCode =
        App.context.packageManager.getPackageInfo(App.context.packageName, 0).versionCode
    } catch (e: PackageManager.NameNotFoundException) {
      Timber.v(e)
    }
    return versionCode
  }

  fun getOnlineVersionCode(release: Release): Int {
    // 自己的二改版 release 用 tag/name 形如 "v2.1.2.1-custom"，
    // 版本号取 v 后面那串点分数字：2.1.2.1 -> 21201，
    // 与 app/build.gradle.kts 里的 versionCode 对得上。
    // 上游旧格式 "Release-v1.3.5.2-80" 仍然兼容，取末尾那个 build 号。
    val candidates = listOfNotNull(release.tag_name, release.name)
    for (raw in candidates) {
      val text = raw.trim()
      if (text.isEmpty()) continue
      val versionPart = text.removePrefix("v").substringBefore('-')
      val numbers = versionPart.split('.').mapNotNull { it.toIntOrNull() }
      if (numbers.size >= 3) {
        val major = numbers[0]
        val minor = numbers[1]
        val patch = numbers[2]
        val rev = numbers.getOrElse(3) { 0 }
        return major * 10000 + minor * 1000 + patch * 100 + rev
      }
      val parts = text.split("-")
      if (parts.size >= 3) {
        parts.last().toIntOrNull()?.let { return it }
      }
    }
    return 0
  }

  companion object {

    private const val TAG = "InAppUpdater"

    private const val UNIQUE_NAME = "download_apk"

    private const val UPDATE_NOTIFICATION_CHANNEL_ID = "update_notification"
    private const val UPDATE_NOTIFICATION_ID = 3

    /** 二改版自己的仓库，检查更新只跟这里比。 */
    private const val REPO_OWNER = "xqe-bkflda"

    private const val REPO_NAME = "aplayer-custom"
  }
}
