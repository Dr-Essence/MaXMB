//! Android: the native side of the system (MaxmbPlugin.kt, in the Android
//! project's own sources), reached through Tauri's mobile plugin bridge.
//!
//!   * the installed apps, and the games among them, put in the Game column
//!     (a folder each in the Games folder, like any other game: game.json with
//!     `launch: "android-app://<package>"`, and the app's own icon);
//!   * starting an app, or opening an address with the app that handles it;
//!   * the folder and file pickers (the system's own, as paths the app can read).
//!
//! The plugin's commands run on Android's main thread: they're only called from
//! the commands' own threads (never from `setup`), which wait for the answer.

use serde::{de::DeserializeOwned, Deserialize, Serialize};
use serde_json::{json, Map, Value};
use std::path::{Path, PathBuf};
use std::sync::OnceLock;
use tauri::plugin::{Builder, PluginHandle, TauriPlugin};
use tauri::{AppHandle, Manager, Wry};

static HANDLE: OnceLock<PluginHandle<Wry>> = OnceLock::new();

pub fn init() -> TauriPlugin<Wry> {
    Builder::new("maxmb")
        .setup(|_app, api| {
            let h = api.register_android_plugin("com.maxibono.maxmb", "MaxmbPlugin")?;
            let _ = HANDLE.set(h);
            Ok(())
        })
        .build()
}

fn call<T: DeserializeOwned>(cmd: &str, args: impl Serialize) -> Option<T> {
    let h = HANDLE.get()?;
    match h.run_mobile_plugin::<T>(cmd, args) {
        Ok(v) => Some(v),
        Err(e) => { crate::log::line("WARN", "android", &format!("{cmd}: {e}")); None }
    }
}

// ------------------------------- storage ----------------------------------

/// Where the system keeps its content (the Games, Music, Photos... folders).
/// The activity decides it before the app starts (MainActivity.kt) and hands
/// it over in PS3XMB_CONTENT (read by paths::content_root):
///   * "MaXMB" at the top of the phone's storage, when the app may use all of
///     it (All Files Access): easy to reach from a computer or a file manager;
///   * else the app's own folder on that storage (Android/data/<app>/files/content).
/// Without it (it never is), the app's own folder on that storage, or its private one.
pub fn content_root(app: &AppHandle) -> PathBuf {
    static ROOT: OnceLock<PathBuf> = OnceLock::new();
    ROOT.get_or_init(|| {
        let p = app.path();
        if let Some(files) = p.document_dir().ok().and_then(|d| d.parent().map(|x| x.to_path_buf())) {
            let d = files.join("content");
            if std::fs::create_dir_all(&d).is_ok() { return d; }
        }
        p.app_data_dir().map(|d| d.join("content")).unwrap_or_else(|_| PathBuf::from("content"))
    }).clone()
}

/// The app's own temporary folder (Android has no shared one): what
/// `std::env::temp_dir()` answers from now on. Set first thing at start.
pub fn set_temp_dir(app: &AppHandle) {
    if let Ok(c) = app.path().app_cache_dir() {
        let _ = std::fs::create_dir_all(&c);
        std::env::set_var("TMPDIR", &c);
    }
}

/// The PS3's own files when they're built in (resources/ps3), copied out of
/// the package by the activity into its private folder (MAXMB_BUNDLED).
pub fn bundled_dir(_app: &AppHandle) -> Option<PathBuf> {
    std::env::var_os("MAXMB_BUNDLED").map(PathBuf::from).filter(|d| d.is_dir())
}

// ------------------------------- pickers ----------------------------------

#[derive(Deserialize)]
struct Picked { path: Option<String> }

/// The system's folder picker: the folder as a path (None: cancelled, or not
/// a folder on the device's storage).
pub fn pick_folder(_app: &AppHandle) -> Option<String> {
    call::<Picked>("pickFolder", json!({}))?.path.filter(|p| !p.is_empty())
}

/// The system's file picker, for files with these extensions.
pub fn pick_file(_app: &AppHandle, exts: &[String]) -> Option<String> {
    call::<Picked>("pickFile", json!({ "exts": exts }))?.path.filter(|p| !p.is_empty())
}

// --------------------------- apps and launching ----------------------------

/// Starts an app (android-app://<package>) or opens an address (https://...,
/// market://..., a file's path) with the app that handles it.
pub fn open(target: &str) -> Result<(), String> {
    #[derive(Deserialize)]
    struct R { ok: bool, #[serde(default)] message: String }
    match call::<R>("open", json!({ "target": target })) {
        Some(r) if r.ok => Ok(()),
        Some(r) => Err(r.message),
        None => Err("Android didn't answer".into()),
    }
}

#[derive(Deserialize, Debug, Clone)]
#[serde(rename_all = "camelCase")]
pub struct AndroidApp {
    pub package: String,
    pub label: String,
    #[serde(default)] pub is_game: bool,
    #[serde(default)] pub icon: Option<String>,
    #[serde(default)] pub version: String,
    #[serde(default)] pub installed: i64,
    #[serde(default)] pub updated: i64,
}

/// The apps that can be started (their icons written in `icon_dir`).
pub fn list_apps(icon_dir: &Path) -> Vec<AndroidApp> {
    #[derive(Deserialize)]
    struct R { apps: Vec<AndroidApp> }
    let _ = std::fs::create_dir_all(icon_dir);
    call::<R>("listApps", json!({ "iconDir": icon_dir.display().to_string() })).map(|r| r.apps).unwrap_or_default()
}

fn fmt_ms(ms: i64) -> String {
    use chrono::TimeZone;
    chrono::Local.timestamp_millis_opt(ms).single().map(|d| d.format("%Y-%m-%d %H:%M").to_string()).unwrap_or_default()
}

pub const LAUNCH_PREFIX: &str = "android-app://";

/// Settings > Game Settings > Android Apps: "games" (the default: only the
/// apps Android knows as games), "all" (every app that can be started), "off".
pub fn apps_mode(s: &crate::models::Settings) -> String {
    s.extra.get("androidApps").and_then(|v| v.as_str()).unwrap_or("games").to_string()
}

/// Android Apps changed since the apps were last put in (then they're put in
/// again at once, whenever the last time was).
pub fn mode_changed(s: &crate::models::Settings) -> bool {
    static LAST: std::sync::Mutex<Option<String>> = std::sync::Mutex::new(None);
    let now = apps_mode(s);
    let mut g = LAST.lock().unwrap_or_else(|e| e.into_inner());
    let changed = g.as_deref().map(|m| m != now).unwrap_or(false);
    *g = Some(now);
    changed
}

/// The installed apps in the Game column: a folder in the Games folder for each
/// new one (or each game, see `apps_mode`), and the folders of apps that were
/// uninstalled (or are no longer wanted) taken away. A folder the user deleted
/// isn't made again (kept in data/android_apps.json). Returns how many were added.
pub fn sync_apps(app: &AppHandle) -> usize {
    let s = crate::current_settings(app);
    let mode = apps_mode(&s);
    let games = crate::paths::games_dir(app);
    let record_file = crate::paths::data_dir(app).join("android_apps.json");
    // { package: { "folder": "...", "deleted": bool } }
    let mut rec: Map<String, Value> = std::fs::read_to_string(&record_file).ok()
        .and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default();
    let icon_dir = crate::paths::data_dir(app).join("cache").join("android_icons");
    let apps = if mode == "off" { Vec::new() } else { list_apps(&icon_dir) };
    if mode != "off" && apps.is_empty() { return 0; }   // (no answer: nothing is taken away)
    let own = app.config().identifier.clone();
    let wanted: Vec<&AndroidApp> = apps.iter()
        .filter(|a| a.package != own && (mode == "all" || a.is_game)).collect();
    let mut changed = false;
    // gone (uninstalled, or not wanted any more): its folder goes, when it's still the one made for it
    let keep: std::collections::HashSet<&str> = wanted.iter().map(|a| a.package.as_str()).collect();
    for (pkg, v) in rec.clone() {
        if keep.contains(pkg.as_str()) { continue; }
        if let Some(f) = v.get("folder").and_then(|f| f.as_str()) {
            let dir = PathBuf::from(f);
            let ours = crate::library::read_meta(&dir).and_then(|m| m.get("launch").and_then(|l| l.as_str()).map(|l| l == format!("{LAUNCH_PREFIX}{pkg}"))).unwrap_or(false);
            if ours && dir.starts_with(&games) { let _ = std::fs::remove_dir_all(&dir); }
        }
        // (a deleted one stays remembered while it's installed and wanted; otherwise forgotten)
        rec.remove(&pkg);
        changed = true;
    }
    let mut added = 0;
    for a in wanted {
        if let Some(v) = rec.get(&a.package) {
            let folder = v.get("folder").and_then(|f| f.as_str()).map(PathBuf::from);
            match folder {
                // still there: its icon brought up to date (an app's update may change it)
                Some(d) if d.is_dir() => { refresh_icon(&d, a); continue; }
                // the user deleted it: left out
                _ => {
                    if v.get("deleted").and_then(|x| x.as_bool()) != Some(true) {
                        rec.insert(a.package.clone(), json!({ "folder": v.get("folder").cloned().unwrap_or(Value::Null), "deleted": true }));
                        changed = true;
                    }
                    continue;
                }
            }
        }
        let name = crate::sections::safe_name(&a.label);
        let mut dir = games.join(&name);
        let mut n = 2;
        while dir.exists() { dir = games.join(format!("{name} ({n})")); n += 1; }
        if std::fs::create_dir_all(&dir).is_err() { continue; }
        let meta = json!({
            "title": a.label,
            "parentalControl": null,
            "created": fmt_ms(if a.updated > 0 { a.updated } else { a.installed }),
            "size": "",
            "version": a.version,
            "starts": fmt_ms(a.installed),
            "isDisc": false,
            "console": "Android",
            "launch": format!("{LAUNCH_PREFIX}{}", a.package),
            "store": "Android",
            "androidPackage": a.package,
        });
        if crate::paths::write_whole(&dir.join("game.json"), serde_json::to_vec_pretty(&meta).unwrap_or_default()).is_err() {
            let _ = std::fs::remove_dir_all(&dir);
            continue;
        }
        refresh_icon(&dir, a);
        rec.insert(a.package.clone(), json!({ "folder": dir.display().to_string(), "deleted": false }));
        changed = true;
        added += 1;
    }
    if changed {
        let _ = crate::paths::write_whole(&record_file, serde_json::to_vec_pretty(&Value::Object(rec)).unwrap_or_default());
    }
    if added > 0 { crate::log::line("INFO", "android", &format!("{added} installed app(s) added to the Game column")); }
    added
}

/// The app's own icon as the game's icon.png (only one the system put in:
/// an icon chosen by the user, see `.android-icon`, is left alone).
fn refresh_icon(dir: &Path, a: &AndroidApp) {
    let Some(src) = a.icon.as_deref().map(PathBuf::from).filter(|p| p.is_file()) else { return };
    let to = dir.join("icon.png");
    let mark = dir.join(".android-icon");
    let ours = !to.exists() || mark.is_file();
    if !ours { return; }
    let same = std::fs::metadata(&src).ok().map(|m| m.len()) == std::fs::metadata(&to).ok().map(|m| m.len())
        && std::fs::read(&src).ok() == std::fs::read(&to).ok();
    if same { return; }
    if std::fs::copy(&src, &to).is_ok() { let _ = std::fs::write(&mark, a.package.as_bytes()); }
}
