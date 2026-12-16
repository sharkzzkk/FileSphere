package io.github.abdurazaaqmohammed.ui.main;

import android.app.Activity;
import android.os.Build;
import android.view.View;
import android.view.animation.PathInterpolator;

/**
 * iOS-style splash hand-off (Android 12+): the icon zooms up slightly while the
 * whole splash fades out, revealing the app. No-op on older versions.
 */
final class Ios27Splash {
    private Ios27Splash() { }

    static void install(Activity activity) {
        if (Build.VERSION.SDK_INT < 31) return;
        try {
            activity.getSplashScreen().setOnExitAnimationListener(provider -> {
                View v = provider.getIconView();
                if (v == null) {
                    provider.remove();
                    return;
                }
                v.animate()
                        .alpha(0f).scaleX(1.12f).scaleY(1.12f)
                        .setDuration(380)
                        .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f))
                        .withEndAction(provider::remove)
                        .start();
            });
        } catch (Throwable ignored) {
        }
    }
}
