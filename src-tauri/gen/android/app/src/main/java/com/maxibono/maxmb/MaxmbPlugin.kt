package com.maxibono.maxmb

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import androidx.activity.result.ActivityResult
import androidx.core.content.FileProvider
import app.tauri.annotation.ActivityCallback
import app.tauri.annotation.Command
import app.tauri.annotation.InvokeArg
import app.tauri.annotation.TauriPlugin
import app.tauri.plugin.Invoke
import app.tauri.plugin.JSArray
import app.tauri.plugin.JSObject
import app.tauri.plugin.Plugin
import java.io.File
import java.io.FileOutputStream

@InvokeArg
class OpenArgs {
  var target: String = ""
}

@InvokeArg
class ListAppsArgs {
  var iconDir: String = ""
}

@InvokeArg
class PickFileArgs {
  var exts: List<String> = emptyList()
}

/**
 * MaXMB's native side on Android (reached from src-tauri/src/android.rs):
 * the installed apps (listed, with their icons, and started), addresses and
 * files opened with the app that handles them, and the system's pickers
 * answered as paths the Rust side can read.
 */
@TauriPlugin
class MaxmbPlugin(private val activity: Activity) : Plugin(activity) {

  // ------------------------------- apps --------------------------------

  @Command
  fun listApps(invoke: Invoke) {
    val args = invoke.parseArgs(ListAppsArgs::class.java)
    Thread {
      try {
        val pm = activity.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val found = pm.queryIntentActivities(main, 0)
        // (TVs list their apps under the Leanback launcher)
        val tv = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        @Suppress("DEPRECATION")
        val all = found + pm.queryIntentActivities(tv, 0)
        val seen = HashSet<String>()
        val out = JSArray()
        val iconDir = File(args.iconDir)
        iconDir.mkdirs()
        for (ri in all) {
          val pkg = ri.activityInfo?.packageName ?: continue
          if (!seen.add(pkg)) continue
          val ai: ApplicationInfo = ri.activityInfo.applicationInfo
          @Suppress("DEPRECATION")
          val isGame = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && ai.category == ApplicationInfo.CATEGORY_GAME) ||
            (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0
          val o = JSObject()
          o.put("package", pkg)
          o.put("label", ri.loadLabel(pm)?.toString() ?: pkg)
          o.put("isGame", isGame)
          try {
            @Suppress("DEPRECATION")
            val pi = pm.getPackageInfo(pkg, 0)
            o.put("version", pi.versionName ?: "")
            o.put("installed", pi.firstInstallTime)
            o.put("updated", pi.lastUpdateTime)
          } catch (_: Exception) {}
          try {
            val f = File(iconDir, "$pkg.png")
            if (writeIcon(ri.loadIcon(pm), f)) o.put("icon", f.absolutePath)
          } catch (_: Exception) {}
          out.put(o)
        }
        val res = JSObject()
        res.put("apps", out)
        invoke.resolve(res)
      } catch (e: Exception) {
        invoke.reject(e.message ?: "listing the apps failed")
      }
    }.start()
  }

  private fun writeIcon(d: android.graphics.drawable.Drawable, f: File): Boolean {
    val size = 256
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    d.setBounds(0, 0, size, size)
    d.draw(c)
    val tmp = File(f.parentFile, f.name + ".part")
    FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    bmp.recycle()
    return tmp.renameTo(f)
  }

  /** android-app://<package>, an address (https://, market://...), or a file's path. */
  @Command
  fun open(invoke: Invoke) {
    val target = invoke.parseArgs(OpenArgs::class.java).target.trim()
    val res = JSObject()
    try {
      val intent: Intent? = when {
        target.startsWith("android-app://") -> {
          val pkg = target.removePrefix("android-app://").trim('/').substringBefore('/')
          activity.packageManager.getLaunchIntentForPackage(pkg)
            ?: activity.packageManager.getLeanbackLaunchIntentForPackage(pkg)
        }
        target.startsWith("/") || target.startsWith("file://") -> {
          val f = File(target.removePrefix("file://"))
          val uri = FileProvider.getUriForFile(activity, activity.packageName + ".fileprovider", f)
          val ext = f.extension.lowercase()
          val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
          Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        else -> Intent(Intent.ACTION_VIEW, Uri.parse(target))
      }
      if (intent == null) {
        res.put("ok", false); res.put("message", "The app isn't installed")
      } else {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity.startActivity(intent)
        res.put("ok", true)
      }
    } catch (e: ActivityNotFoundException) {
      res.put("ok", false); res.put("message", "No app can open it")
    } catch (e: Exception) {
      res.put("ok", false); res.put("message", e.message ?: "couldn't be opened")
    }
    invoke.resolve(res)
  }

  // ------------------------------ pickers -------------------------------

  @Command
  fun pickFolder(invoke: Invoke) {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
    startActivityForResult(invoke, intent, "folderPicked")
  }

  @ActivityCallback
  fun folderPicked(invoke: Invoke, result: ActivityResult) {
    val res = JSObject()
    val uri = result.data?.data
    if (result.resultCode == Activity.RESULT_OK && uri != null) res.put("path", treeToPath(uri))
    invoke.resolve(res)
  }

  @Command
  fun pickFile(invoke: Invoke) {
    val exts = invoke.parseArgs(PickFileArgs::class.java).exts.map { it.lowercase().trimStart('.') }
    val mimes = exts.mapNotNull { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }.distinct()
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
    intent.type = if (mimes.size == 1) mimes[0] else "*/*"
    if (mimes.size > 1 && mimes.size == exts.size) intent.putExtra(Intent.EXTRA_MIME_TYPES, mimes.toTypedArray())
    startActivityForResult(invoke, intent, "filePicked")
  }

  @ActivityCallback
  fun filePicked(invoke: Invoke, result: ActivityResult) {
    val res = JSObject()
    val uri = result.data?.data
    if (result.resultCode == Activity.RESULT_OK && uri != null) {
      // a file on the device's storage: its path; otherwise (a cloud file...) a copy in the app's folder
      var path = docToPath(uri)
      if (path == null || !File(path).canRead()) path = copyIn(uri)
      res.put("path", path)
    }
    invoke.resolve(res)
  }

  /** A file chosen in the system's picker, as its path on the storage (null: not on it). */
  private fun docToPath(uri: Uri): String? {
    if ("file".equals(uri.scheme, ignoreCase = true)) return uri.path
    return try {
      if (uri.authority != "com.android.externalstorage.documents") return null
      idToPath(DocumentsContract.getDocumentId(uri))?.takeIf { File(it).isFile }
    } catch (_: Exception) {
      null
    }
  }

  /** A folder chosen in the system's picker (a "tree"), as its path on the storage. */
  private fun treeToPath(uri: Uri): String? {
    return try {
      idToPath(DocumentsContract.getTreeDocumentId(uri))?.takeIf { File(it).isDirectory }
    } catch (_: Exception) {
      null
    }
  }

  /** "primary:Music/Albums" (or "<card id>:...") as a path on the storage. */
  private fun idToPath(docId: String): String? {
    return try {
      val type = docId.substringBefore(':')
      val rel = docId.substringAfter(':', "")
      val base = if (type.equals("primary", ignoreCase = true)) {
        Environment.getExternalStorageDirectory().absolutePath
      } else {
        // a memory card / USB drive: /storage/<its id>
        "/storage/$type"
      }
      if (rel.isEmpty()) base else "$base/$rel"
    } catch (_: Exception) {
      null
    }
  }

  private fun copyIn(uri: Uri): String? {
    return try {
      var name = "file"
      activity.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) name = it.getString(0) ?: name
      }
      val dir = File(activity.getExternalFilesDir(null) ?: activity.filesDir, "Picked")
      dir.mkdirs()
      val f = File(dir, name.replace('/', '_'))
      activity.contentResolver.openInputStream(uri)?.use { i -> FileOutputStream(f).use { o -> i.copyTo(o) } }
      f.absolutePath
    } catch (_: Exception) {
      null
    }
  }
}
