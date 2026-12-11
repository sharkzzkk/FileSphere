package io.github.abdurazaaqmohammed.feature.apk;

import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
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

        pickBtn.setOnClickListener(v -> showFolderPicker());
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
            if (!isLikelyProject(projectDir)) {
                statusTv.setText(R.string.apk_compiler_not_project);
                buildBtn.setEnabled(true); // let them try anyway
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

    private boolean isLikelyProject(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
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

    private void showFolderPicker() {
        File start = projectDir != null && projectDir.exists() ? projectDir : Environment.getExternalStorageDirectory();
        if (start == null || !start.exists()) start = getFilesDir();
        browseTo(start);
    }

    private void browseTo(File dir) {
        File[] children = dir.listFiles();
        List<File> dirs = new ArrayList<>();
        if (children != null) {
            for (File f : children) {
                if (f.isDirectory() && !f.getName().startsWith(".")) dirs.add(f);
            }
        }
        Collections.sort(dirs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));

        List<String> names = new ArrayList<>();
        names.add(getString(R.string.apk_compiler_pick_folder) + ":\n" + dir.getAbsolutePath());
        if (dir.getParentFile() != null) names.add("..");
        for (File d : dirs) names.add(d.getName() + "/");

        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, names);
        MaterialAlertDialogBuilder b = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.apk_compiler_pick_folder)
                .setAdapter(adapter, (dialog, which) -> {
                    if (which == 0) {
                        setProjectDir(dir);
                    } else if (which == 1 && dir.getParentFile() != null) {
                        browseTo(dir.getParentFile());
                    } else {
                        int idx = which - (dir.getParentFile() != null ? 2 : 1);
                        if (idx >= 0 && idx < dirs.size()) browseTo(dirs.get(idx));
                    }
                })
                .setNegativeButton(android.R.string.cancel, null);
        // Also allow selecting current dir via neutral
        b.setNeutralButton(R.string.select, (d, w) -> setProjectDir(dir));
        b.show();
    }

    private void startBuild() {
        if (projectDir == null || !projectDir.isDirectory()) {
            Toast.makeText(this, R.string.apk_compiler_no_folder, Toast.LENGTH_SHORT).show();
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
