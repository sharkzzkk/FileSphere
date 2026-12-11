package io.github.abdurazaaqmohammed.plugins.ipc;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import java.util.concurrent.CountDownLatch;

/** Debug-only host for Activity-result IPC regression testing. */
public final class TerminalPluginTestActivity extends Activity {
    public static volatile CountDownLatch resultLatch;
    public static volatile String message;
    public static volatile int code;
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!getPackageName().endsWith(".editorregression")) { finish(); return; }
        Intent request = getIntent().getParcelableExtra("request");
        if (request == null) { finish(); return; }
        startActivityForResult(request, 1);
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request,result,data);
        code=result;
        message=data == null ? null : data.getStringExtra(PluginContracts.EXTRA_MESSAGE);
        if (resultLatch != null) resultLatch.countDown();
        finish();
    }
}
