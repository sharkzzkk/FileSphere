package io.github.abdurazaaqmohammed.feature.apk;

import android.content.Context;

import com.reandroid.apk.APKLogger;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import io.github.abdurazaaqmohammed.util.archive.Aapt2Jni;
import io.github.abdurazaaqmohammed.utils.ApkZipAlignUtil;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;

/**
 * Minimal on-device compiler for simple Android Gradle source projects (plain Java, no Kotlin,
 * no external AAR deps). Designed for small test projects like AppTeste.
 */
public final class GradleProjectCompiler {

    public interface Progress { void onMessage(String message); }
    public static final class Result { public final File apk; Result(File apk){this.apk=apk;} }

    private static final String[] ANDROID_JAR_URLS = {
            "https://raw.githubusercontent.com/Sable/android-platforms/master/android-34/android.jar",
            "https://raw.githubusercontent.com/Sable/android-platforms/master/android-33/android.jar"
    };
    private static final String ECJ_URL =
            "https://repo1.maven.org/maven2/org/eclipse/jdt/ecj/3.26.0/ecj-3.26.0.jar";
    private static final String R8_URL =
            "https://dl.google.com/android/maven2/com/android/tools/r8/8.3.37/r8-8.3.37.jar";

    private final Context context;
    private final File projectDir;
    private final APKLogger logger;
    private final Progress progress;

    public GradleProjectCompiler(Context context, File projectDir, APKLogger logger, Progress progress) {
        this.context = context.getApplicationContext();
        this.projectDir = projectDir;
        this.logger = logger;
        this.progress = progress;
    }

    public static boolean isGradleProject(File dir) {
        return dir != null && dir.isDirectory()
                && (new File(dir, "settings.gradle").isFile() || new File(dir, "settings.gradle.kts").isFile())
                && new File(dir, "app").isDirectory()
                && (new File(dir, "app/build.gradle").isFile() || new File(dir, "app/build.gradle.kts").isFile());
    }

    public Result build() throws Exception {
        log("Projeto Gradle detectado: " + projectDir.getName());
        ProjectSpec spec = ProjectSpec.read(projectDir);
        log("package=" + spec.packageName + " compileSdk=" + spec.compileSdk + " minSdk=" + spec.minSdk);

        File work = new File(context.getCacheDir(), "gradle-build-" + System.currentTimeMillis());
        File gen = new File(work, "gen"); mkdirs(gen);
        File obj = new File(work, "obj"); mkdirs(obj);
        File dexDir = new File(work, "dex"); mkdirs(dexDir);
        File compiledRes = new File(work, "compiled_res.zip");
        File baseApk = new File(work, "base.apk");
        File alignedApk = new File(work, "aligned.apk");

        File toolsDir = new File(context.getNoBackupFilesDir(), "android-build-tools");
        mkdirs(toolsDir);
        File androidJar = new File(toolsDir, "android-34.jar");
        if (!(androidJar.isFile() && androidJar.length() > 1024)) {
            // Prefer a full SDK platform jar; local Termux aapt android.jar may not work with aapt2 link.
            androidJar = ensureTool(androidJar, ANDROID_JAR_URLS, "android.jar (API 34)");
        }
        File ecj = ensureTool(new File(toolsDir, "ecj-3.26.0.jar"), ECJ_URL, "ECJ compiler");
        File d8 = ensureTool(new File(toolsDir, "r8-8.3.37.jar"), R8_URL, "D8/R8 dexer");
        File aapt2 = ensureAapt2();

        File manifest = spec.manifest;
        File resDir = new File(spec.appDir, "src/main/res");
        List<File> javaFiles = collectJava(new File(spec.appDir, "src/main/java"));
        if (javaFiles.isEmpty()) throw new IOException("Nenhum .java em app/src/main/java");
        log("Fontes Java: " + javaFiles.size());

        if (resDir.isDirectory() && hasChildren(resDir)) {
            File flatDir = new File(work, "flat"); mkdirs(flatDir);
            log("Compilando recursos (aapt2 compile)...");
            runAapt2(aapt2, Arrays.asList(aapt2.getAbsolutePath(), "compile", "--dir", resDir.getAbsolutePath(), "-o", flatDir.getAbsolutePath()), work);
            zipFlatFiles(flatDir, compiledRes);
        } else {
            try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(compiledRes))) { /* empty */ }
        }

        File manifestForLink = prepareManifestForLink(manifest, spec.packageName, work);
        List<String> link = new ArrayList<>(Arrays.asList(
                aapt2.getAbsolutePath(), "link",
                "-o", baseApk.getAbsolutePath(),
                "-I", androidJar.getAbsolutePath(),
                "--manifest", manifestForLink.getAbsolutePath(),
                "--java", gen.getAbsolutePath(),
                "--auto-add-overlay"));
        if (spec.minSdk > 0) { link.add("--min-sdk-version"); link.add(String.valueOf(spec.minSdk)); }
        if (spec.targetSdk > 0) { link.add("--target-sdk-version"); link.add(String.valueOf(spec.targetSdk)); }
        if (spec.versionCode > 0) { link.add("--version-code"); link.add(String.valueOf(spec.versionCode)); }
        if (spec.versionName != null && !spec.versionName.isEmpty()) { link.add("--version-name"); link.add(spec.versionName); }
        // Helps AGP namespace-only manifests on older aapt2.
        if (spec.packageName != null && !spec.packageName.isEmpty()) { link.add("--rename-manifest-package"); link.add(spec.packageName); }
        if (compiledRes.isFile() && compiledRes.length() > 22) link.add(compiledRes.getAbsolutePath());
        log("Linkando recursos (aapt2 link)...");
        runAapt2(aapt2, link, work);
        if (!baseApk.isFile()) throw new IOException("aapt2 link não gerou base.apk");

        List<File> allJava = new ArrayList<>(javaFiles);
        allJava.addAll(collectJava(gen));
        File sourcesList = new File(work, "sources.txt");
        try (FileOutputStream fos = new FileOutputStream(sourcesList)) {
            for (File j : allJava) { fos.write((j.getAbsolutePath() + "\n").getBytes("UTF-8")); }
        }
        log("Compilando Java (ECJ)...");
        runJavaMain(ecj, "org.eclipse.jdt.internal.compiler.batch.Main", new String[]{
                "-1.8", "-source", "1.8", "-target", "1.8", "-nowarn", "-proc:none",
                "-classpath", androidJar.getAbsolutePath(),
                "-d", obj.getAbsolutePath(),
                "@" + sourcesList.getAbsolutePath()
        }, work);
        List<File> classes = collectClasses(obj);
        if (classes.isEmpty()) throw new IOException("Compilação Java não gerou .class. Veja o log.");

        log("Gerando DEX (D8)...");
        List<String> d8Args = new ArrayList<>();
        d8Args.add("--output"); d8Args.add(dexDir.getAbsolutePath());
        d8Args.add("--lib"); d8Args.add(androidJar.getAbsolutePath());
        d8Args.add("--min-api"); d8Args.add(String.valueOf(Math.max(21, spec.minSdk)));
        for (File c : classes) d8Args.add(c.getAbsolutePath());
        runJavaMain(d8, "com.android.tools.r8.D8", d8Args.toArray(new String[0]), work);
        File[] dexs = dexDir.listFiles((d,n) -> n.endsWith(".dex"));
        if (dexs == null || dexs.length == 0) throw new IOException("D8 não gerou classes.dex");

        File packaged = new File(work, "packaged.apk");
        log("Empacotando APK...");
        packageApk(baseApk, packaged, dexDir, spec.appDir);

        log("Zipalign...");
        File finalApk = packaged;
        try {
            File tmpAligned = new File(work, "aligned.apk");
            // ApkZipAlignUtil has no simple align(File,File,int); use rebuildApk for alignment-safe copy.
            ApkZipAlignUtil.rebuildApk(packaged, tmpAligned, null, null, null, null);
            if (tmpAligned.isFile() && tmpAligned.length() > 0) finalApk = tmpAligned;
        } catch (Throwable t) {
            log("Zipalign falhou (" + t.getMessage() + "), usando APK sem align.");
            finalApk = packaged;
        }
        File out = new File(projectDir, projectDir.getName() + "-built.apk");
        if (out.exists()) out = new File(projectDir, projectDir.getName() + "-built-" + System.currentTimeMillis() + ".apk");
        copyFile(finalApk, out);
        deleteTreeQuiet(work);
        log("APK pronto: " + out.getName());
        return new Result(out);
    }

    private File ensureAapt2() throws Exception {
        File bin = Aapt2BinaryManager.binary(context);
        if (bin == null || !bin.isFile()) {
            log("Baixando AAPT2...");
            Aapt2BinaryManager.download(context, (done, total) -> {
                if (total > 0) log("AAPT2: " + (done * 100 / total) + "%");
            });
            bin = Aapt2BinaryManager.binary(context);
        }
        if (bin == null || !bin.isFile()) throw new IOException("AAPT2 indisponível. Abra o editor/otimizador de APK uma vez para instalar o AAPT2.");
        if (!Aapt2Jni.isAvailable()) throw new IOException("Runner AAPT2 nativo indisponível neste build.");
        return bin;
    }

    private void runAapt2(File aapt2, List<String> cmd, File cwd) throws Exception {
        File logFile = new File(cwd, "aapt2.log");
        String[] args = cmd.toArray(new String[0]);
        long offset = Aapt2BinaryManager.mainOffset(context);
        int code = Aapt2Jni.run(aapt2, args, logFile, cwd, offset);
        String out = readSmall(logFile);
        if (code != 0) throw new IOException("aapt2 falhou (exit " + code + ")\n" + tail(out, 4000));
        if (!out.trim().isEmpty()) log(tail(out, 800));
    }

    private void runJavaMain(File jar, String mainClass, String[] args, File cwd) throws Exception {
        // Prefer DexClassLoader (Android can dexopt plain jars on some devices); fall back to URLClassLoader.
        ClassLoader cl;
        File odex = new File(context.getCodeCacheDir(), "tool-odex");
        //noinspection ResultOfMethodCallIgnored
        odex.mkdirs();
        try {
            cl = new dalvik.system.DexClassLoader(jar.getAbsolutePath(), odex.getAbsolutePath(), null, context.getClassLoader());
        } catch (Throwable t) {
            cl = new java.net.URLClassLoader(new java.net.URL[]{jar.toURI().toURL()}, context.getClassLoader());
        }
        Thread t = Thread.currentThread();
        ClassLoader prev = t.getContextClassLoader();
        t.setContextClassLoader(cl);
        try {
            Class<?> cls = Class.forName(mainClass, true, cl);

            // ECJ: use compile(args, outWriter, errWriter) to avoid System.exit.
            if (mainClass.endsWith(".Main") && mainClass.contains("eclipse")) {
                try {
                    java.io.StringWriter swOut = new java.io.StringWriter();
                    java.io.StringWriter swErr = new java.io.StringWriter();
                    java.io.PrintWriter outW = new java.io.PrintWriter(swOut, true);
                    java.io.PrintWriter errW = new java.io.PrintWriter(swErr, true);
                    Method compile = cls.getMethod("compile", String[].class, java.io.PrintWriter.class, java.io.PrintWriter.class);
                    Object ok = compile.invoke(null, (Object) args, outW, errW);
                    String outTxt = (swOut.toString() + "\n" + swErr.toString()).trim();
                    if (!outTxt.isEmpty()) log(tail(outTxt, 4000));
                    if (ok instanceof Boolean && !((Boolean) ok)) {
                        throw new IOException("ECJ falhou.\n" + tail(outTxt, 4000));
                    }
                    return;
                } catch (NoSuchMethodException ignored) {
                    // fall through
                }
            }

            // D8: prefer D8.run(D8Command) to avoid System.exit.
            if (mainClass.endsWith(".D8")) {
                try {
                    Class<?> cmdBuilderCls = Class.forName("com.android.tools.r8.D8Command$Builder", true, cl);
                    Object builder = cmdBuilderCls.getConstructor().newInstance();
                    Method setMinApi = cmdBuilderCls.getMethod("setMinApiLevel", int.class);
                    Method addProgramFiles = cmdBuilderCls.getMethod("addProgramFiles", java.util.Collection.class);
                    Method addLibraryFiles = cmdBuilderCls.getMethod("addLibraryFiles", java.util.Collection.class);
                    Class<?> outputMode = Class.forName("com.android.tools.r8.OutputMode", true, cl);
                    Method setOutput = cmdBuilderCls.getMethod("setOutput", java.nio.file.Path.class, outputMode);
                    Method build = cmdBuilderCls.getMethod("build");
                    @SuppressWarnings({"unchecked","rawtypes"})
                    Object dexMode = Enum.valueOf((Class<? extends Enum>) outputMode.asSubclass(Enum.class), "DexIndexed");

                    File outDir = null; File lib = null; List<java.nio.file.Path> programs = new ArrayList<>();
                    for (int i = 0; i < args.length; i++) {
                        String a = args[i];
                        if ("--output".equals(a) && i + 1 < args.length) { outDir = new File(args[++i]); }
                        else if ("--lib".equals(a) && i + 1 < args.length) { lib = new File(args[++i]); }
                        else if ("--min-api".equals(a) && i + 1 < args.length) { setMinApi.invoke(builder, Integer.parseInt(args[++i])); }
                        else if (!a.startsWith("--")) { programs.add(new File(a).toPath()); }
                    }
                    if (outDir == null) throw new IOException("D8: saída ausente");
                    mkdirs(outDir);
                    addProgramFiles.invoke(builder, programs);
                    if (lib != null) addLibraryFiles.invoke(builder, Collections.singletonList(lib.toPath()));
                    setOutput.invoke(builder, outDir.toPath(), dexMode);
                    Object cmd = build.invoke(builder);
                    Method run = cls.getMethod("run", Class.forName("com.android.tools.r8.D8Command", true, cl));
                    run.invoke(null, cmd);
                    return;
                } catch (Throwable d8e) {
                    log("D8 API direta falhou, tentando main: " + d8e);
                    // fall through to main
                }
            }

            Method m = null;
            try { m = cls.getMethod("main", String[].class); } catch (Throwable ignored) {}
            if (m != null) {
                try {
                    m.invoke(null, (Object) args);
                } catch (java.lang.reflect.InvocationTargetException ite) {
                    Throwable c = ite.getCause() != null ? ite.getCause() : ite;
                    if (c instanceof SecurityException) throw new IOException(mainClass + " bloqueado: " + c.getMessage(), c);
                    throw new IOException(mainClass + " falhou: " + c, c);
                }
            } else {
                throw new IOException("Main não encontrado em " + mainClass);
            }
        } finally {
            t.setContextClassLoader(prev);
            try { if (cl instanceof java.io.Closeable) ((java.io.Closeable) cl).close(); } catch (Throwable ignored) {}
        }
    }

    private File ensureTool(File dest, String url, String label) throws Exception {
        return ensureTool(dest, new String[]{url}, label);
    }

    private File ensureTool(File dest, String[] urls, String label) throws Exception {
        if (dest.isFile() && dest.length() > 1024) return dest;
        File tmp = new File(dest.getParentFile(), dest.getName() + ".tmp");
        IOException last = null;
        for (String url : urls) {
            try {
                log("Baixando " + label + "...");
                download(url, tmp);
                if (tmp.length() < 1024) throw new IOException("Download inválido: " + label);
                // basic zip/jar sanity
                if (dest.getName().endsWith(".jar")) {
                    try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(tmp)) { /* ok */ }
                }
                if (dest.exists() && !dest.delete()) { /* ignore */ }
                if (!tmp.renameTo(dest)) { copyFile(tmp, dest); //noinspection ResultOfMethodCallIgnored
                    tmp.delete(); }
                return dest;
            } catch (IOException e) {
                last = e;
                log("Falha baixando " + label + ": " + e.getMessage());
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
        throw last != null ? last : new IOException("Falha ao baixar " + label);
    }

    private void download(String url, File out) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(120000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "XFileManager");
        int code = c.getResponseCode();
        if (code / 100 == 3) {
            String loc = c.getHeaderField("Location");
            c.disconnect();
            c = (HttpURLConnection) new URL(loc).openConnection();
            c.setConnectTimeout(20000); c.setReadTimeout(120000); c.setRequestProperty("User-Agent", "XFileManager");
            code = c.getResponseCode();
        }
        if (code < 200 || code >= 300) throw new IOException("HTTP " + code + " ao baixar " + url + " (verifique internet/permissão de rede)");
        long total = c.getContentLengthLong();
        try (InputStream in = new BufferedInputStream(c.getInputStream());
             OutputStream os = new BufferedOutputStream(new FileOutputStream(out))) {
            byte[] buf = new byte[65536];
            int n; long done = 0; long last = 0;
            while ((n = in.read(buf)) >= 0) {
                os.write(buf, 0, n); done += n;
                if (total > 0 && done - last > 1024 * 1024) { last = done; log("Download " + (done*100/total) + "%"); }
            }
        } finally { c.disconnect(); }
    }

    private void packageApk(File baseApk, File outApk, File dexDir, File appDir) throws Exception {
        File assets = new File(appDir, "src/main/assets");
        File jniLibs = new File(appDir, "src/main/jniLibs");
        File nativeLibs = new File(appDir, "src/main/lib");
        try (ZipFile zf = new ZipFile(baseApk); ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(outApk)))) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            byte[] buf = new byte[8192];
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                if (name.endsWith(".dex")) continue; // replace
                ZipEntry ne = new ZipEntry(name);
                ne.setTime(e.getTime());
                if (name.equals("resources.arsc") || name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".webp")) {
                    ne.setMethod(ZipEntry.STORED);
                    byte[] bytes = readAll(zf.getInputStream(e));
                    ne.setSize(bytes.length); ne.setCompressedSize(bytes.length);
                    java.util.zip.CRC32 crc = new java.util.zip.CRC32(); crc.update(bytes); ne.setCrc(crc.getValue());
                    zos.putNextEntry(ne); zos.write(bytes);
                } else {
                    zos.putNextEntry(ne);
                    try (InputStream is = zf.getInputStream(e)) { copy(is, zos, buf); }
                }
                zos.closeEntry();
            }
            // add dexes
            File[] dexs = dexDir.listFiles((d,n)->n.endsWith(".dex"));
            if (dexs != null) {
                Arrays.sort(dexs, (a,b)->a.getName().compareTo(b.getName()));
                for (File d : dexs) addStoredOrDeflated(zos, d, d.getName(), buf);
            }
            // assets
            if (assets.isDirectory()) addTree(zos, assets, "assets", buf);
            if (jniLibs.isDirectory()) addTree(zos, jniLibs, "lib", buf);
            else if (nativeLibs.isDirectory()) addTree(zos, nativeLibs, "lib", buf);
        }
    }

    private void addTree(ZipOutputStream zos, File dir, String prefix, byte[] buf) throws Exception {
        List<File> files = collectFiles(dir);
        for (File f : files) {
            if (f.isDirectory()) continue;
            String rel = prefix + "/" + rel(dir, f).replace(File.separatorChar,'/');
            addStoredOrDeflated(zos, f, rel, buf);
        }
    }

    private void addStoredOrDeflated(ZipOutputStream zos, File f, String name, byte[] buf) throws Exception {
        ZipEntry ne = new ZipEntry(name);
        ne.setTime(f.lastModified());
        boolean store = name.endsWith(".so") || name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".webp") || name.equals("resources.arsc");
        if (store) {
            byte[] bytes = readAll(new FileInputStream(f));
            ne.setMethod(ZipEntry.STORED);
            ne.setSize(bytes.length); ne.setCompressedSize(bytes.length);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32(); crc.update(bytes); ne.setCrc(crc.getValue());
            zos.putNextEntry(ne); zos.write(bytes);
        } else {
            zos.putNextEntry(ne);
            try (InputStream is = new FileInputStream(f)) { copy(is, zos, buf); }
        }
        zos.closeEntry();
    }

    private static void zipFlatFiles(File flatDir, File out) throws Exception {
        File[] flats = flatDir.listFiles((d,n) -> n.endsWith(".flat"));
        if (flats == null) flats = new File[0];
        Arrays.sort(flats, (a,b)->a.getName().compareTo(b.getName()));
        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(out)))) {
            byte[] buf = new byte[8192];
            for (File f : flats) {
                ZipEntry e = new ZipEntry(f.getName());
                e.setTime(f.lastModified());
                zos.putNextEntry(e);
                try (InputStream is = new FileInputStream(f)) { copy(is, zos, buf); }
                zos.closeEntry();
            }
        }
    }

    private static boolean hasChildren(File dir){ File[] c=dir.listFiles(); return c!=null && c.length>0; }
    private static File prepareManifestForLink(File manifest, String pkg, File work) throws Exception {
        String xml = ProjectSpec.readText(manifest);
        if (xml == null) xml = "";
        // If manifest already has package= keep it.
        if (ProjectSpec.attr(xml, "package") != null) return manifest;
        if (pkg == null || pkg.trim().isEmpty()) return manifest;
        String patched = xml;
        // Insert package attribute into <manifest ...>
        int i = patched.indexOf("<manifest");
        if (i >= 0) {
            int gt = patched.indexOf('>', i);
            if (gt > i) {
                String head = patched.substring(i, gt);
                if (!head.contains("package=")) {
                    patched = patched.substring(0, i) + head + " package=\"" + pkg + "\"" + patched.substring(gt);
                }
            }
        }
        if (patched.equals(xml)) return manifest;
        File out = new File(work, "AndroidManifest.patched.xml");
        try (FileOutputStream fos = new FileOutputStream(out)) { fos.write(patched.getBytes("UTF-8")); }
        return out;
    }

    private static void mkdirs(File f) throws IOException { if (!f.mkdirs() && !f.isDirectory()) throw new IOException("mkdir failed: "+f); }
    private static void copy(InputStream is, OutputStream os, byte[] buf) throws IOException { int n; while((n=is.read(buf))>=0) os.write(buf,0,n); }
    private static byte[] readAll(InputStream is) throws IOException { java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(); byte[] b=new byte[8192]; int n; try(InputStream i=is){ while((n=i.read(b))>=0) bos.write(b,0,n);} return bos.toByteArray(); }
    private static void copyFile(File s, File d) throws Exception { try(InputStream is=new FileInputStream(s); OutputStream os=new FileOutputStream(d)){ byte[] b=new byte[8192]; int n; while((n=is.read(b))>=0) os.write(b,0,n);} }
    private static String rel(File base, File f){ String p=f.getAbsolutePath(); String b=base.getAbsolutePath(); if(p.startsWith(b)) { p=p.substring(b.length()); if(p.startsWith(File.separator)) p=p.substring(1);} return p; }
    private static void deleteTreeQuiet(File f){ try{ deleteTree(f);}catch(Throwable ignored){} }
    private static void deleteTree(File f){ if(f==null||!f.exists()) return; if(f.isDirectory()){ File[] c=f.listFiles(); if(c!=null) for(File x:c) deleteTree(x);} //noinspection ResultOfMethodCallIgnored
        f.delete(); }
    private static List<File> collectJava(File dir){ return collect(dir, ".java"); }
    private static List<File> collectClasses(File dir){ return collect(dir, ".class"); }
    private static List<File> collect(File dir, String ext){ List<File> out=new ArrayList<>(); if(dir==null||!dir.isDirectory()) return out; File[] c=dir.listFiles(); if(c==null) return out; Arrays.sort(c,(a,b)->a.getName().compareTo(b.getName())); for(File f:c){ if(f.isDirectory()) out.addAll(collect(f,ext)); else if(f.getName().endsWith(ext)) out.add(f);} return out; }
    private static List<File> collectFiles(File dir){ List<File> out=new ArrayList<>(); if(dir==null||!dir.isDirectory()) return out; File[] c=dir.listFiles(); if(c==null) return out; for(File f:c){ out.add(f); if(f.isDirectory()) out.addAll(collectFiles(f)); } return out; }
    private static String readSmall(File f){ try{ if(!f.isFile()) return ""; byte[] b=readAll(new FileInputStream(f)); if(b.length>8000) return new String(Arrays.copyOfRange(b,b.length-8000,b.length)); return new String(b);}catch(Throwable e){return "";} }
    private static String tail(String s,int max){ if(s==null) return ""; return s.length()<=max?s:s.substring(s.length()-max); }

    private void log(String msg){ try{ if(logger!=null) logger.logMessage(msg);}catch(Throwable ignored){} try{ if(progress!=null) progress.onMessage(msg);}catch(Throwable ignored){} }

    static final class ProjectSpec {
        final File appDir; final File manifest; final String packageName; final int compileSdk; final int minSdk; final int targetSdk; final int versionCode; final String versionName;
        ProjectSpec(File appDir, File manifest, String packageName, int compileSdk, int minSdk, int targetSdk, int versionCode, String versionName){
            this.appDir=appDir; this.manifest=manifest; this.packageName=packageName; this.compileSdk=compileSdk; this.minSdk=minSdk; this.targetSdk=targetSdk; this.versionCode=versionCode; this.versionName=versionName;
        }
        static ProjectSpec read(File root) throws Exception {
            File appDir = new File(root, "app");
            File manifest = new File(appDir, "src/main/AndroidManifest.xml");
            if (!manifest.isFile()) throw new IOException("AndroidManifest.xml não encontrado em app/src/main/");
            String manifestText = readText(manifest);
            String pkg = attr(manifestText, "package");
            File gradle = new File(appDir, "build.gradle");
            if (!gradle.isFile()) gradle = new File(appDir, "build.gradle.kts");
            String g = gradle.isFile()?readText(gradle):"";
            if (pkg == null || pkg.isEmpty()) pkg = match(g, "namespace\\s*[=\\(]?\\s*['\"]([^'\"]+)['\"]");
            if (pkg == null || pkg.isEmpty()) pkg = match(g, "applicationId\\s*[=\\(]?\\s*['\"]([^'\"]+)['\"]");
            if (pkg == null || pkg.isEmpty()) throw new IOException("Não foi possível detectar o package/applicationId");
            int compileSdk = parseInt(match(g, "compileSdk\\s*[= ]\\s*(\\d+)"), 34);
            int minSdk = parseInt(match(g, "minSdk\\s*[= ]\\s*(\\d+)"), 21);
            int targetSdk = parseInt(match(g, "targetSdk\\s*[= ]\\s*(\\d+)"), compileSdk);
            int versionCode = parseInt(match(g, "versionCode\\s*[= ]\\s*(\\d+)"), 1);
            String versionName = match(g, "versionName\\s*[= ]\\s*['\"]([^'\"]+)['\"]");
            if (versionName == null) versionName = "1.0";
            return new ProjectSpec(appDir, manifest, pkg, compileSdk, minSdk, targetSdk, versionCode, versionName);
        }
        static String readText(File f) throws Exception { byte[] b = readAll(new FileInputStream(f)); return new String(b, "UTF-8"); }
        static String attr(String xml, String name){ Matcher m = Pattern.compile("\\b"+Pattern.quote(name)+"\\s*=\\s*\"([^\"]+)\"").matcher(xml); return m.find()?m.group(1):null; }
        static String match(String s, String re){ Matcher m = Pattern.compile(re).matcher(s); return m.find()?m.group(1):null; }
        static int parseInt(String s, int def){ try{ return s==null?def:Integer.parseInt(s.trim()); }catch(Exception e){ return def;} }
    }
}
