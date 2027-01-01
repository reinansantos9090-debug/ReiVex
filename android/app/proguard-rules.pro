# JNI uses exact binary class/method names. Keep the existing native
# download and advertisement-filtering interfaces intact when R8 shrinks the
# compact preview and release APKs.
-keep class com.reivex.browser.downloads.DownloadNativeCopy { *; }
-keep class io.github.edsuns.adblockclient.AdBlockClient { *; }
-keep class io.github.edsuns.adblockclient.MatchResult { *; }

# FFmpegKit loads and calls native libraries using JNI/reflection. This Java
# bridge is small compared with the native FFmpeg binary; retain the bridge
# rather than risk broken remuxing after obfuscation.
-keep class com.arthenica.ffmpegkit.** { *; }

# WebView bridge methods must remain callable from injected JavaScript,
# even if their only references are dynamic JavaScript strings.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Tombstone workers scheduled by older versions must keep their FQCN.
-keep class com.reivex.browser.feeds.FeedSyncWorker { <init>(android.content.Context, androidx.work.WorkerParameters); }
-keep class com.reivex.browser.updates.ReleaseCheckWorker { <init>(android.content.Context, androidx.work.WorkerParameters); }
-keep class com.reivex.browser.activity.monitoring.PublicGithubActivityWorker { <init>(android.content.Context, androidx.work.WorkerParameters); }

# Saved-state enums are stored by name; keep class and constant names stable
# across R8 builds so older bundles can never reference vanished names.
-keep class com.reivex.browser.dashboard.Destination { *; }
-keep class com.reivex.browser.settings.SettingsGroup { *; }
-keep class com.reivex.browser.settings.SettingsTarget { *; }
-keep class com.reivex.browser.settings.AboutPage { *; }

-keep class com.reivex.browser.downloads.CompletedFilesSort { *; }
-keep class com.reivex.browser.downloads.TransferBucket { *; }
