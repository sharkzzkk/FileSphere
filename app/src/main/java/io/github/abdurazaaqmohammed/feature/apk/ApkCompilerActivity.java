package io.github.abdurazaaqmohammed.feature.apk;

import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.FileProvider;
import androidx.preference.PreferenceManager;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.reandroid.apk.APKLogger;
import com.reandroid.apkeditor.compile.BuildOptions;
import com.reandroid.apkeditor.compile.Builder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.feature.apk.SignWrapper;
import io.github.abdurazaaqmohammed.ui.common.base.BaseActivity;
import io.github.abdurazaaqmohammed.ui.main.SignatureKeyDialog;
import io.github.abdurazaaqmohammed.util.io.FileUtils;
import io.github.abdurazaaqmohammed.util.io.ProgressManager;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;
import io.github.abdurazaaqmohammed.util.misc.ErrorUtil;
import io.github.codehasan.colorpicker.extensions.Extensions;

/**
 * Compiles a decompiled APK project folder into an APK, optionally signs it,
 * and offers delivery actions (share/install/open folder).
 */
public class ApkCompilerActivity extends BaseActivity {

    public static final String EXTRA_PROJECT_PATH = "project_path";
    private static final int REQUEST_PROJECT_ZIP = 7421;
    private static final long MAX_ZIP_UNPACK_BYTES = 512L * 1024L * 1024L;

    private TextView folderPathTv;
    private TextView statusTv;
    private TextView outputTv;
    private MaterialButton buildBtn;
    private MaterialButton pickBtn;
    private MaterialButton shareBtn;
    private MaterialButton installBtn;
    private MaterialButton openFolderBtn;
    private CheckBox autoSignCb;
    private View resultCard;

    private File projectDir;
    private File outputApk;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_apk_compiler);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        folderPathTv = findViewById(R.id.tv_project_path);
        statusTv = findViewById(R.id.tv_status);
        outputTv = findViewById(R.id.tv_output);
        buildBtn = findViewById(R.id.btn_build);
        pickBtn = findViewById(R.id.btn_pick_folder);
        shareBtn = findViewById(R.id.btn_share);
        installBtn = findViewById(R.id.btn_install);
        openFolderBtn = findViewById(R.id.btn_open_folder);
        autoSignCb = findViewById(R.id.cb_auto_sign);
        resultCard = findViewById(R.id.card_result);

        SharedPreferences settings = PreferenceManager.getDefaultSharedPreferences(this);
        autoSignCb.setChecked(settings.getBoolean("autosign", true));
        autoSignCb.setOnCheckedChangeListener((b, checked) -> settings.edit().putBoolean("autosign", checked).apply());

        pickBtn.setOnClickListener(v -> showZipPicker());
        buildBtn.setOnClickListener(v -> startBuild());
        shareBtn.setOnClickListener(v -> shareApk());
        installBtn.setOnClickListener(v -> installApk());
        openFolderBtn.setOnClickListener(v -> openOutputFolder());

        String fromIntent = getIntent() != null ? getIntent().getStringExtra(EXTRA_PROJECT_PATH) : null;
        if (!TextUtils.isEmpty(fromIntent)) {
            setProjectDir(new File(fromIntent));
        } else {
            // Try common last path
            String last = settings.getString("apk_compiler_last_project", "");
            if (!TextUtils.isEmpty(last)) setProjectDir(new File(last));
            else updateProjectUi();
        }
    }

    private void setProjectDir(File dir) {
        projectDir = dir;
        if (dir != null) {
            PreferenceManager.getDefaultSharedPreferences(this).edit()
                    .putString("apk_compiler_last_project", dir.getAbsolutePath()).apply();
        }
        outputApk = null;
        updateProjectUi();
    }

    private void updateProjectUi() {
        if (projectDir == null) {
            folderPathTv.setText(R.string.apk_compiler_no_folder);
            statusTv.setText(R.string.apk_compiler_ready);
            buildBtn.setEnabled(false);
        } else {
            folderPathTv.setText(projectDir.getAbsolutePath());
            if (isGradleSourceProject(projectDir)) {
                statusTv.setText(R.string.apk_compiler_gradle_project);
                // Allow build: we attempt on-device Gradle-source compilation for simple projects.
                buildBtn.setEnabled(true);
            } else if (!isLikelyProject(projectDir)) {
                statusTv.setText(R.string.apk_compiler_not_project);
                buildBtn.setEnabled(false);
            } else {
                statusTv.setText(R.string.apk_compiler_ready);
                buildBtn.setEnabled(true);
            }
        }
        resultCard.setVisibility(outputApk != null && outputApk.exists() ? View.VISIBLE : View.GONE);
        if (outputApk != null && outputApk.exists()) {
            outputTv.setText(getString(R.string.apk_compiler_output, outputApk.getAbsolutePath()));
        }
    }

    private boolean isGradleSourceProject(File dir) {
        return dir != null && dir.isDirectory()
                && (new File(dir, "settings.gradle").isFile() || new File(dir, "settings.gradle.kts").isFile())
                && new File(dir, "app").isDirectory()
                && (new File(dir, "app/build.gradle").isFile() || new File(dir, "app/build.gradle.kts").isFile());
    }

    private boolean isLikelyProject(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        if (isGradleSourceProject(dir)) return true;
        File manifest = new File(dir, "AndroidManifest.xml");
        if (!manifest.isFile()) return false;
        // common decompiled layouts
        return new File(dir, "apktool.yml").isFile()
                || new File(dir, "resources.arsc").isFile()
                || new File(dir, "resources").isDirectory()
                || new File(dir, "res").isDirectory()
                || new File(dir, "smali").isDirectory()
                || new File(dir, "classes.dex").isFile()
                || new File(dir, "uncompressed-files.json").isFile();
    }

    /** Opens Android's document picker for a ZIP file, never a directory picker. */
    private void showZipPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/zip", "application/x-zip-compressed"});
        try {
            startActivityForResult(intent, REQUEST_PROJECT_ZIP);
        } catch (RuntimeException error) {
            // A few old file managers do not advertise application/zip; allow their
            // generic document UI while still validating the extension below.
            intent.setType("application/octet-stream");
            startActivityForResult(intent, REQUEST_PROJECT_ZIP);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_PROJECT_ZIP || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        String name = displayName(uri);
        if (name == null || !name.toLowerCase(java.util.Locale.ROOT).endsWith(".zip")) {
            Toast.makeText(this, R.string.apk_compiler_zip_only, Toast.LENGTH_LONG).show();
            return;
        }
        extractSelectedZip(uri, name);
    }

    private String displayName(Uri uri) {
        try (android.database.Cursor cursor = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) return cursor.getString(0);
        } catch (Exception ignored) { }
        String path = uri.getLastPathSegment();
        return path == null ? null : path.substring(path.lastIndexOf('/') + 1);
    }

    private void extractSelectedZip(Uri uri, String archiveName) {
        pickBtn.setEnabled(false);
        buildBtn.setEnabled(false);
        statusTv.setText(R.string.apk_compiler_extracting_zip);
        AppExecutors.io().execute(() -> {
            File extractionRoot = null;
            try {
                File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                File parent = new File(downloads, "XFM-APK-Projects");
                if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory()) parent = new File(getCacheDir(), "apk-projects");
                if (!parent.exists() && !parent.mkdirs()) throw new IOException("não foi possível criar a pasta de projetos");
                String base = archiveName.substring(0, archiveName.length() - 4).replaceAll("[^A-Za-z0-9._-]", "_");
                extractionRoot = FileUtils.getUnusedFile(parent, base);
                if (!extractionRoot.mkdirs()) throw new IOException("não foi possível criar a pasta extraída");
                unpackZip(uri, extractionRoot);
                File project = collapseSingleRoot(extractionRoot);
                if (!isLikelyProject(project)) throw new IOException(getString(R.string.apk_compiler_not_project));
                File selectedProject = project;
                AppExecutors.runOnUiIfAlive(this, () -> {
                    pickBtn.setEnabled(true);
                    setProjectDir(selectedProject);
                    statusTv.setText(R.string.apk_compiler_ready);
                    Toast.makeText(this, R.string.apk_compiler_zip_loaded, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception error) {
                if (extractionRoot != null) deleteTree(extractionRoot);
                String message = error.getMessage() == null ? getString(R.string.apk_compiler_zip_failed) : error.getMessage();
                AppExecutors.runOnUiIfAlive(this, () -> {
                    pickBtn.setEnabled(true);
                    updateProjectUi();
                    new ErrorUtil(this).showError(new IOException(message, error));
                });
            }
        });
    }

    private void unpackZip(Uri uri, File destination) throws IOException {
        long total = 0;
        try (InputStream raw = getContentResolver().openInputStream(uri)) {
            if (raw == null) throw new IOException("não foi possível abrir o ZIP");
            try (ZipInputStream zip = new ZipInputStream(new java.io.BufferedInputStream(raw))) {
                ZipEntry entry;
                byte[] buffer = new byte[8192];
                while ((entry = zip.getNextEntry()) != null) {
                    String name = entry.getName();
                    if (name == null || name.isEmpty() || name.startsWith("/") || name.contains("\\")) {
                        throw new IOException("ZIP inválido: caminho inseguro");
                    }
                    File out = new File(destination, name);
                    String root = destination.getCanonicalPath() + File.separator;
                    if (!out.getCanonicalPath().startsWith(root)) throw new IOException("ZIP inválido: caminho inseguro");
                    if (entry.isDirectory()) {
                        if (!out.mkdirs() && !out.isDirectory()) throw new IOException("não foi possível extrair diretório");
                        continue;
                    }
                    File parent = out.getParentFile();
                    if (parent != null && !parent.mkdirs() && !parent.isDirectory()) throw new IOException("não foi possível criar diretório");
                    try (OutputStream output = new FileOutputStream(out)) {
                        int read;
                        while ((read = zip.read(buffer)) != -1) {
                            total += read;
                            if (total > MAX_ZIP_UNPACK_BYTES) throw new IOException("ZIP excede o limite de 512 MB");
                            output.write(buffer, 0, read);
                        }
                    }
                    zip.closeEntry();
                }
            }
        }
    }

    private File collapseSingleRoot(File root) {
        File[] children = root.listFiles(file -> !file.getName().startsWith("."));
        if (children != null && children.length == 1 && children[0].isDirectory()) return children[0];
        return root;
    }

    private void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private void startBuild() {
        if (projectDir == null || !projectDir.isDirectory()) {
            Toast.makeText(this, R.string.apk_compiler_no_folder, Toast.LENGTH_SHORT).show();
            return;
        }
        if (isGradleSourceProject(projectDir)) {
            startGradleBuild();
            return;
        }
        File manifest = new File(projectDir, "AndroidManifest.xml");
        if (!manifest.isFile()) {
            Toast.makeText(this, R.string.apk_compiler_not_project, Toast.LENGTH_LONG).show();
            return;
        }

        // Show build options dialog (reuse layout from build options)
        BuildOptions bo = new BuildOptions();
        LayoutInflater inflater = LayoutInflater.from(this);
        View content = inflater.inflate(R.layout.dialog_build_options_content, null, false);
        RadioGroup rgExtract = content.findViewById(R.id.rg_extract_native_libs);
        RadioGroup rgDexLib = content.findViewById(R.id.rg_dex_lib);
        CheckBox cbVrd = content.findViewById(R.id.cb_vrd);
        CheckBox cbNoCache = content.findViewById(R.id.cb_no_cache);
        CheckBox cbDexProfile = content.findViewById(R.id.cb_dex_profile);
        TextInputEditText etResDir = content.findViewById(R.id.et_res_dir);
        CheckBox autosign = content.findViewById(R.id.autosign);

        rgExtract.addView(makeRadio("manifest", "Default"));
        rgExtract.addView(makeRadio("none", "None"));
        rgExtract.addView(makeRadio("false", "False"));
        rgExtract.addView(makeRadio("true", "True"));
        selectRadio(rgExtract, bo.extractNativeLibs != null ? bo.extractNativeLibs : "manifest");
        rgDexLib.addView(makeRadio(BuildOptions.DEX_LIB_INTERNAL, "Internal (REAndroid)"));
        rgDexLib.addView(makeRadio(BuildOptions.DEX_LIB_JF, "developer-krushna"));
        selectRadio(rgDexLib, bo.dexLib != null ? bo.dexLib : BuildOptions.DEX_LIB_INTERNAL);
        cbVrd.setChecked(bo.validateResDir);
        cbNoCache.setChecked(bo.noCache);
        cbDexProfile.setChecked(bo.dexProfile);
        if (bo.resDirName != null) etResDir.setText(bo.resDirName);

        SharedPreferences settings = PreferenceManager.getDefaultSharedPreferences(this);
        final boolean[] sign = new boolean[]{settings.getBoolean("autosign", true)};
        autosign.setChecked(sign[0]);
        autosign.setOnCheckedChangeListener((buttonView, isChecked) -> {
            sign[0] = isChecked;
            settings.edit().putBoolean("autosign", isChecked).apply();
            autoSignCb.setChecked(isChecked);
        });
        View signSettings = content.findViewById(R.id.sign_settings);
        signSettings.setOnClickListener(v -> SignatureKeyDialog.show(this));

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.apk_compiler_title)
                .setView(content)
                .setPositiveButton(R.string.apk_compiler_build, (dialog, which) -> {
                    boolean xml = new File(projectDir, "resources").isDirectory() || new File(projectDir, "res").isDirectory() || new File(projectDir, "resources.arsc").isFile();
                    boolean json = new File(projectDir, "uncompressed-files.json").isFile();
                    bo.type = xml ? BuildOptions.TYPE_XML : json ? BuildOptions.TYPE_JSON : BuildOptions.TYPE_RAW;
                    bo.extractNativeLibs = radioValue(rgExtract, "manifest");
                    bo.dexLib = radioValue(rgDexLib, BuildOptions.DEX_LIB_INTERNAL);
                    bo.validateResDir = cbVrd.isChecked();
                    bo.noCache = cbNoCache.isChecked();
                    bo.dexProfile = cbDexProfile.isChecked();
                    CharSequence resDirName = etResDir.getText();
                    String resDir = TextUtils.isEmpty(resDirName) ? "" : resDirName.toString().trim();
                    bo.resDirName = resDir.isEmpty() ? null : resDir;
                    bo.inputFile = projectDir;
                    bo.outputFile = new File(projectDir, projectDir.getName() + ".apk");

                    if (sign[0]) {
                        SignWrapper.requireAuth(this, sw -> runBuildWithSigner(bo, sw));
                    } else {
                        runBuildWithSigner(bo, null);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void startGradleBuild() {
        final File dir = projectDir;
        if (dir == null) return;
        final boolean sign = autoSignCb.isChecked();
        ProgressManager pm = new ProgressManager(this, true).show();
        statusTv.setText(getString(R.string.apk_compiler_building, dir.getName()));
        buildBtn.setEnabled(false);
        AppExecutors.io().execute(() -> {
            try {
                APKLogger logger = pm.getLogger();
                GradleProjectCompiler compiler = new GradleProjectCompiler(getApplicationContext(), dir, logger, msg -> {
                    AppExecutors.runOnUiIfAlive(this, () -> statusTv.setText(msg));
                });
                GradleProjectCompiler.Result result = compiler.build();
                File out = result.apk;
                if (sign) {
                    final File[] signed = new File[]{out};
                    final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                    final Exception[] signErr = new Exception[1];
                    AppExecutors.runOnUiIfAlive(this, () -> SignWrapper.requireAuth(this, sw -> {
                        AppExecutors.io().execute(() -> {
                            try {
                                logger.logMessage(getString(R.string.signing, signed[0].getName()));
                                sw.signApk(signed[0]);
                            } catch (Exception e) { signErr[0] = e; }
                            finally { latch.countDown(); }
                        });
                    }, () -> { signErr[0] = new IOException("Assinatura cancelada."); latch.countDown(); }));
                    latch.await();
                    if (signErr[0] != null) throw signErr[0];
                }
                logger.close();
                File finalOut = out;
                pm.dismiss();
                AppExecutors.runOnUiIfAlive(this, () -> {
                    buildBtn.setEnabled(true);
                    outputApk = finalOut;
                    statusTv.setText(getString(R.string.apk_compiler_success, finalOut.getName()));
                    updateProjectUi();
                    Extensions.showMessage(this, getString(R.string.apk_compiler_success, finalOut.getName()));
                });
            } catch (Exception e) {
                pm.dismiss();
                AppExecutors.runOnUiIfAlive(this, () -> {
                    buildBtn.setEnabled(true);
                    statusTv.setText(R.string.apk_compiler_failed);
                    new ErrorUtil(this).showError(e);
                });
            }
        });
    }

    private void runBuild(BuildOptions bo, boolean sign) {
        if (sign) {
            SignWrapper.requireAuth(this, sw -> runBuildWithSigner(bo, sw));
        } else {
            runBuildWithSigner(bo, null);
        }
    }

    private void runBuildWithSigner(BuildOptions bo, @Nullable SignWrapper signer) {
        ProgressManager pm = new ProgressManager(this, true).show();
        statusTv.setText(getString(R.string.apk_compiler_building, projectDir.getName()));
        buildBtn.setEnabled(false);
        AppExecutors.io().execute(() -> {
            try {
                APKLogger logger = pm.getLogger();
                // Ensure unique output
                File out = bo.outputFile;
                if (out.exists()) {
                    out = FileUtils.getUnusedFile(projectDir, projectDir.getName() + "_rebuilt.apk");
                    bo.outputFile = out;
                }
                new Builder(bo, logger).runCommand();
                if (signer != null) {
                    logger.logMessage(getString(R.string.signing, out.getName()));
                    signer.signApk(out);
                }
                logger.close();
                File finalOut = out;
                pm.dismiss();
                AppExecutors.runOnUiIfAlive(this, () -> {
                    buildBtn.setEnabled(true);
                    outputApk = finalOut;
                    statusTv.setText(getString(R.string.apk_compiler_success, finalOut.getName()));
                    updateProjectUi();
                    Extensions.showMessage(this, getString(R.string.apk_compiler_success, finalOut.getName()));
                });
            } catch (Exception e) {
                pm.dismiss();
                AppExecutors.runOnUiIfAlive(this, () -> {
                    buildBtn.setEnabled(true);
                    statusTv.setText(R.string.apk_compiler_failed);
                    new ErrorUtil(this).showError(e);
                });
            }
        });
    }

    private void shareApk() {
        if (outputApk == null || !outputApk.exists()) return;
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".provider", outputApk);
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("application/vnd.android.package-archive");
            i.putExtra(Intent.EXTRA_STREAM, uri);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, getString(R.string.apk_compiler_share)));
        } catch (Exception e) {
            new ErrorUtil(this).showError(e);
        }
    }

    private void installApk() {
        if (outputApk == null || !outputApk.exists()) return;
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".provider", outputApk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            new ErrorUtil(this).showError(e);
        }
    }

    private void openOutputFolder() {
        if (outputApk == null) return;
        File folder = outputApk.getParentFile();
        if (folder == null) folder = projectDir;
        if (folder == null) return;
        try {
            // Open in app's main file manager
            Intent i = new Intent(this, io.github.abdurazaaqmohammed.ui.main.MainActivity.class);
            i.putExtra("path", folder.getAbsolutePath());
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        } catch (Exception e) {
            Extensions.showMessage(this, folder.getAbsolutePath());
        }
    }

    private android.widget.RadioButton makeRadio(String value, String label) {
        android.widget.RadioButton rb = new android.widget.RadioButton(this);
        rb.setText(label);
        rb.setTag(value);
        return rb;
    }

    private void selectRadio(RadioGroup rg, String value) {
        for (int i = 0; i < rg.getChildCount(); i++) {
            View c = rg.getChildAt(i);
            if (c instanceof android.widget.RadioButton && value.equals(c.getTag())) {
                ((android.widget.RadioButton) c).setChecked(true);
                return;
            }
        }
        if (rg.getChildCount() > 0 && rg.getChildAt(0) instanceof android.widget.RadioButton) {
            ((android.widget.RadioButton) rg.getChildAt(0)).setChecked(true);
        }
    }

    private String radioValue(RadioGroup rg, String def) {
        int id = rg.getCheckedRadioButtonId();
        if (id == View.NO_ID) return def;
        View v = rg.findViewById(id);
        return v != null && v.getTag() != null ? String.valueOf(v.getTag()) : def;
    }
}
