package io.github.abdurazaaqmohammed.feature.apk;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import java.io.File;
import java.util.List;

/** Entry points for handing a single APK to Android's package installer. */
public final class InstallUtil {
    private InstallUtil() {}

    public static void installApk(Context context, File file) {
        if (context == null || file == null || !file.isFile()) return;

        // Android does not show the install confirmation until this per-app
        // capability is enabled.  Going straight to this screen also avoids
        // the generic installer intent silently finishing on some OEM builds.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !context.getPackageManager().canRequestPackageInstalls()) {
            Intent settings = new Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + context.getPackageName()));
            settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                context.startActivity(settings);
            } catch (Exception ignored) {
                Intent fallback = new Intent(Settings.ACTION_SECURITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(fallback);
            }
            return;
        }

        // This must match the manifest's ${applicationId}.provider.  The old
        // hard-coded com.shark.xfilemanager authority threw before Android
        // could display its install dialog, then repeated the same failure in
        // its fallback path and closed the caller.
        Uri uri = Build.VERSION.SDK_INT < 24
                ? Uri.fromFile(file)
                : FileProvider.getUriForFile(context, context.getPackageName() + ".provider", file);
        Intent intent = new Intent(Intent.ACTION_INSTALL_PACKAGE)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
        } catch (Exception installIntentFailed) {
            Intent viewIntent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(viewIntent);
        }
    }

    public static void installApkWithDialog(Activity activity, File file) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        new ApkInstallDialogHelper(activity).installSingleApk(file);
    }

    public static void installSplitApksWithDialog(Activity activity, List<File> apkFiles, String archiveName) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        new ApkInstallDialogHelper(activity).installSplitApks(apkFiles, archiveName);
    }
}
