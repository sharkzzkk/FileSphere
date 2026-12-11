package com.example.mpextsample;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import io.github.abdurazaaqmohammed.plugins.ipc.PluginContracts;

/** Example command that actually transforms the provided arguments in a separate UID. */
public final class TerminalActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String command = getIntent().getStringExtra(PluginContracts.EXTRA_TERMINAL_COMMAND);
        String[] args = getIntent().getStringArrayExtra(PluginContracts.EXTRA_TERMINAL_ARGS);
        if (!"uppercase".equals(command) || args == null) { setResult(RESULT_CANCELED); finish(); return; }
        String text = String.join(" ", args).toUpperCase(java.util.Locale.ROOT);
        setResult(RESULT_OK, new Intent().putExtra(PluginContracts.EXTRA_MESSAGE, text));
        finish();
    }
}
