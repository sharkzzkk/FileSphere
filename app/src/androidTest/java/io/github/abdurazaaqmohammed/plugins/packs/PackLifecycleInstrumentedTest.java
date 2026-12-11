package io.github.abdurazaaqmohammed.plugins.packs;

import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import io.github.abdurazaaqmohammed.plugins.api.PluginRegistry;
import java.io.File;
import org.junit.Test;
import static org.junit.Assert.*;

/** Real DexClassLoader lifecycle with a locally built debug pack, not a fake registry. */
public class PackLifecycleInstrumentedTest {
    @Test public void installLoadDisableEnableRemove() {
        Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertTrue(c.getPackageName().endsWith(".editorregression"));
        File fixture=new File(c.getFilesDir(),"pack-math-fixture.apk");
        assertTrue("Copy debug math pack fixture to files/pack-math-fixture.apk",fixture.isFile());
        PackDescriptor catalog=null;
        for(PackDescriptor p:PackCatalog.loadAsset(c)) if("math".equals(p.id)) catalog=p;
        assertNotNull(catalog);
        PackDescriptor local=new PackDescriptor(catalog.id,catalog.title,catalog.description,catalog.category,catalog.version,
                catalog.versionName,"",PackManager.sha256(fixture),catalog.entryClass,catalog.tools);
        PackManager.uninstallPack(c,"math");
        try {
            assertNull(PackManager.installFromFile(c,local,fixture));
            assertTrue(PackManager.isInstalled(c,"math"));
            assertTrue(PackManager.isLoaded("math"));
            assertEquals("math",PluginRegistry.ownerOf("calc"));
            assertNotNull(PluginRegistry.findCustom("calc"));
            assertNull(PackManager.setEnabled(c,"math",false));
            assertTrue(PackManager.isInstalled(c,"math"));
            assertFalse(PackManager.isEnabled(c,"math"));
            assertNull(PluginRegistry.findCustom("calc"));
            PackManager.loadInstalledPacks(c);
            assertFalse(PackManager.isLoaded("math"));
            assertNull(PackManager.setEnabled(c,"math",true));
            assertEquals("math",PluginRegistry.ownerOf("calc"));
            PackManager.uninstallPack(c,"math");
            assertFalse(PackManager.isInstalled(c,"math"));
            assertNull(PluginRegistry.findCustom("calc"));
        } finally { PackManager.uninstallPack(c,"math"); }
    }
}
