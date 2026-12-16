package io.github.abdurazaaqmohammed.plugins.ipc;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

/** Requires normally installed plugin-sample APK and isolated regression host. */
public class TerminalPluginInstrumentedTest {
    @Test public void discoverAuthorizeInvokeDisable() throws Exception {
        Context c = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String pkg = "com.example.mpextsample";
        assertTrue(c.getPackageName().endsWith(".editorregression"));
        PluginManager.setTerminalAllowed(c,pkg,false);
        PluginHost.removeTrust(c,pkg);
        try {
            assertNotNull(PluginManager.apk(c,pkg));
            assertEquals(1,PluginManager.terminalEndpoints(c,pkg,"uppercase").size());
            PluginHost.ExternalPlugin endpoint=PluginManager.terminalEndpoints(c,pkg,"uppercase").get(0);
            assertFalse(PluginHost.canInvoke(c,endpoint));
            String digest=PluginHost.certDigest(c,pkg); assertNotNull(digest);
            PluginHost.setTrusted(c,pkg,digest,"Sample",true);
            assertFalse(PluginManager.terminalAllowed(c,pkg));
            PluginManager.setTerminalAllowed(c,pkg,true);
            assertTrue(PluginManager.terminalAllowed(c,pkg));
            assertTrue(PluginHost.canInvoke(c,endpoint));
            assertNull(PluginManager.dependencyError(c,endpoint));
            Intent command=PluginHost.explicitIntent(c,endpoint,PluginContracts.ACTION_TERMINAL_COMMAND)
                    .putExtra(PluginContracts.EXTRA_TERMINAL_COMMAND,"uppercase")
                    .putExtra(PluginContracts.EXTRA_TERMINAL_ARGS,new String[]{"hello world"});
            assertEquals(0,command.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
            TerminalPluginTestActivity.resultLatch=new CountDownLatch(1);
            c.startActivity(new Intent(c,TerminalPluginTestActivity.class).putExtra("request",command).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            assertTrue("Plugin did not return a result",TerminalPluginTestActivity.resultLatch.await(15, TimeUnit.SECONDS));
            assertEquals(Activity.RESULT_OK,TerminalPluginTestActivity.code);
            assertEquals("HELLO WORLD",TerminalPluginTestActivity.message);
            PluginHost.setTrusted(c,pkg,digest,"Sample",false);
            assertFalse(PluginManager.terminalAllowed(c,pkg));
            assertFalse(PluginHost.canInvoke(c,endpoint));
        } finally { PluginManager.setTerminalAllowed(c,pkg,false); PluginHost.removeTrust(c,pkg); }
    }
}
