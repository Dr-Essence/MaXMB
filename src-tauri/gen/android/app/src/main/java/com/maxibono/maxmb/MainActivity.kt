package com.maxibono.maxmb

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.system.Os
import android.view.WindowManager
import android.webkit.WebView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.io.FileOutputStream

/**
 * MaXMB on Android: one full screen, landscape, with the system bars hidden.
 *
 * Before the system starts (super.onCreate starts it), the content folder is
 * chosen and handed over in PS3XMB_CONTENT (see src-tauri/src/paths.rs):
 *   - /storage/emulated/0/MaXMB with All Files Access (asked for once, on the
 *     first start: the Games / Music / Photos / Videos folders can then be
 *     filled from a computer or any file manager, and folders anywhere on the
 *     storage can be added as sources);
 *   - otherwise the app's own folder, Android/data/com.maxibono.maxmb/files/content.
 * The files that come with the system (Icon themes, Sound Effects, Avatars,
 * the section pictures) are copied into it once per version, in the background.
 *
 * Back (the gesture or the button) is the system's Circle (○): handed to the page.
 */
class MainActivity : TauriActivity() {
  override val handleBackNavigation: Boolean = false
  private var webView: WebView? = null
  private var askedForAccess = false

  override fun onCreate(savedInstanceState: Bundle?) {
    val root = chooseContentRoot()
    try {
      Os.setenv("PS3XMB_CONTENT", root.absolutePath, true)
      Os.setenv("MAXMB_BUNDLED", File(filesDir, "bundled").absolutePath, true)
    } catch (_: Exception) {}
    unpackBundled(root)

    WindowCompat.setDecorFitsSystemWindows(window, false)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      window.attributes.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }
    super.onCreate(savedInstanceState)
    hideSystemBars()

    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
      override fun handleOnBackPressed() {
        webView?.evaluateJavascript("window.__androidBack && window.__androidBack()", null)
      }
    })

    if (!hasAllFilesAccess() && !prefs().getBoolean("askedAccess", false)) askForAccess()
  }

  override fun onWebViewCreate(webView: WebView) {
    this.webView = webView
    // (sounds, the boot chime and the music, may play before any touch)
    webView.settings.mediaPlaybackRequiresUserGesture = false
  }

  override fun onResume() {
    super.onResume()
    hideSystemBars()
    // All Files Access just given: started anew, so the content folder moves to the storage's MaXMB folder
    if (askedForAccess && hasAllFilesAccess()) {
      askedForAccess = false
      restart()
    }
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) hideSystemBars()
  }

  private fun hideSystemBars() {
    val c = WindowInsetsControllerCompat(window, window.decorView)
    c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    c.hide(WindowInsetsCompat.Type.systemBars())
  }

  // ----------------------------- storage ------------------------------

  private fun prefs() = getSharedPreferences("maxmb", MODE_PRIVATE)

  private fun hasAllFilesAccess(): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
    else ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

  private fun chooseContentRoot(): File {
    if (hasAllFilesAccess()) {
      val d = File(Environment.getExternalStorageDirectory(), "MaXMB")
      if (d.isDirectory || d.mkdirs()) return d
    }
    val own = File(getExternalFilesDir(null) ?: filesDir, "content")
    own.mkdirs()
    return own
  }

  private fun askForAccess() {
    prefs().edit().putBoolean("askedAccess", true).apply()
    AlertDialog.Builder(this)
      .setTitle("Storage access")
      .setMessage(
        "MaXMB reads your games, music, photos and videos from your device's storage.\n\n" +
          "Allow access to all files to keep the system's content in a \"MaXMB\" folder on your storage " +
          "and to add folders from anywhere on it. Without it, the content stays in MaXMB's own app folder."
      )
      .setPositiveButton("Allow") { _, _ -> requestAccess() }
      .setNegativeButton("Not now", null)
      .show()
  }

  @SuppressLint("InlinedApi")
  private fun requestAccess() {
    askedForAccess = true
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      try {
        startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
      } catch (_: Exception) {
        startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
      }
    } else {
      ActivityCompat.requestPermissions(
        this,
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
        1
      )
    }
  }

  override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode == 1 && hasAllFilesAccess()) restart()
  }

  private fun restart() {
    val i = packageManager.getLaunchIntentForPackage(packageName) ?: return
    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    startActivity(i)
    Runtime.getRuntime().exit(0)
  }

  // -------------------------- bundled files ---------------------------

  /**
   * The package's own files copied out, once per version (and once per
   * content folder): content/... into the content folder (a file already
   * there is left as it is), resources/ps3 into the app's private folder.
   */
  private fun unpackBundled(root: File) {
    @Suppress("DEPRECATION")
    val version = try { packageManager.getPackageInfo(packageName, 0).lastUpdateTime } catch (_: Exception) { 0L }
    val key = "unpacked:" + root.absolutePath
    if (prefs().getLong(key, -1L) == version) return
    val am = assets
    // (the small ones at once: the system reads them as it starts)
    copyAssetTree(am, "resources/ps3", File(filesDir, "bundled/resources/ps3"), overwrite = true)
    Thread {
      var ok = true
      for (top in listOf("content/Icon", "content/Sound Effects", "content/Photos", "content/Avatars", "content/README.txt")) {
        ok = copyAssetTree(am, top, File(root, top.removePrefix("content/")), overwrite = false) && ok
      }
      if (ok) prefs().edit().putLong(key, version).apply()
    }.start()
  }

  private fun copyAssetTree(am: android.content.res.AssetManager, path: String, to: File, overwrite: Boolean): Boolean {
    return try {
      val kids = am.list(path) ?: emptyArray()
      if (kids.isEmpty()) {
        // a file (or a folder that isn't there)
        if (to.exists() && !overwrite) return true
        try {
          am.open(path).use { input ->
            to.parentFile?.mkdirs()
            val part = File(to.parentFile, to.name + ".part")
            FileOutputStream(part).use { input.copyTo(it) }
            part.renameTo(to)
          }
        } catch (_: java.io.FileNotFoundException) {
          // (an empty folder, or nothing there)
        }
        true
      } else {
        to.mkdirs()
        var ok = true
        for (k in kids) ok = copyAssetTree(am, "$path/$k", File(to, k), overwrite) && ok
        ok
      }
    } catch (_: Exception) {
      false
    }
  }
}
