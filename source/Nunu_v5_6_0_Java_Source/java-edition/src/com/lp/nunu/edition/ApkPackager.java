package com.lp.nunu.edition;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Pure-Java Android APK packager for Nunu (.nni) applications.
 * Uses Android SDK build-tools (aapt2, javac, d8, zipalign, apksigner) to
 * produce real, signed, installable Android APKs.
 */
public final class ApkPackager {

    public static final class Config {
        public File entryNni;
        public File outputApk;
        public String appName = "Nunu App";
        public String packageName = "com.lp.nunu.app";
        public String versionName = "1.0.0";
        public int versionCode = 1;
        public int minSdk = 21;
        public int targetSdk = 34;
        public File nunuRoot;
        public File sdkDir;
        public File extraAssetsDir;
        public boolean isSelfHost = false;
    }

    public static File detectAndroidSdk(File explicit) {
        if (explicit != null && explicit.isDirectory()) return explicit;
        for (String env : new String[]{"ANDROID_HOME", "ANDROID_SDK_ROOT"}) {
            String v = System.getenv(env);
            if (v != null && !v.isEmpty()) {
                File f = new File(v);
                if (f.isDirectory()) return f;
            }
        }
        File opt = new File("/opt/android-sdk");
        if (opt.isDirectory()) return opt;
        throw new IllegalStateException("Android SDK not found. Set ANDROID_HOME or ANDROID_SDK_ROOT.");
    }

    private static File pickBuildTools(File sdkDir) {
        File bt = new File(sdkDir, "build-tools");
        String[] names = bt.list();
        if (names == null || names.length == 0) {
            throw new IllegalStateException("No build-tools found under " + bt);
        }
        Arrays.sort(names);
        return new File(bt, names[names.length - 1]);
    }

    private static File pickPlatformJar(File sdkDir) {
        File pf = new File(sdkDir, "platforms");
        String[] names = pf.list();
        if (names == null || names.length == 0) {
            throw new IllegalStateException("No Android platforms found under " + pf);
        }
        Arrays.sort(names);
        // Prefer android-34 if present for broad compatibility
        for (String n : names) {
            if (n.equals("android-34")) {
                File j = new File(pf, n + "/android.jar");
                if (j.isFile()) return j;
            }
        }
        return new File(pf, names[names.length - 1] + "/android.jar");
    }

    private static void run(List<String> cmd, File workDir) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(workDir);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        StringBuilder out = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                out.append(line).append('\n');
            }
        }
        int code = p.waitFor();
        if (code != 0) {
            throw new IOException("Command failed (" + code + "): " + String.join(" ", cmd) + "\n" + out);
        }
    }

    private static void writeText(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    private static String escapeXml(String s) {
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static String escapeJava(String s) {
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "");
    }

    public static void packageApk(Config cfg) throws IOException, InterruptedException {
        if (cfg.entryNni == null || !cfg.entryNni.isFile()) {
            throw new IOException("Entry .nni file not found: " + cfg.entryNni);
        }
        File sdkDir = detectAndroidSdk(cfg.sdkDir);
        File buildTools = pickBuildTools(sdkDir);
        File androidJar = pickPlatformJar(sdkDir);

        File aapt2 = new File(buildTools, "aapt2");
        File d8 = new File(buildTools, "d8");
        File zipalign = new File(buildTools, "zipalign");
        File apksigner = new File(buildTools, "apksigner");

        Path tmp = Files.createTempDirectory("nunu-apk-");
        File work = tmp.toFile();
        File resDir = new File(work, "res");
        File valuesDir = new File(resDir, "values");
        File drawableDir = new File(resDir, "drawable");
        File srcDir = new File(work, "src");
        File classesDir = new File(work, "classes");
        File dexDir = new File(work, "dex");
        File assetsDir = new File(work, "assets/app");
        valuesDir.mkdirs();
        drawableDir.mkdirs();
        srcDir.mkdirs();
        classesDir.mkdirs();
        dexDir.mkdirs();
        assetsDir.mkdirs();

        try {
            // 1. AndroidManifest.xml
            String pkg = cfg.packageName;
            File manifest = new File(work, "AndroidManifest.xml");
            writeText(manifest,
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n" +
                "    package=\"" + pkg + "\"\n" +
                "    android:versionCode=\"" + cfg.versionCode + "\"\n" +
                "    android:versionName=\"" + escapeXml(cfg.versionName) + "\">\n" +
                "  <uses-sdk android:minSdkVersion=\"" + cfg.minSdk + "\" android:targetSdkVersion=\"" + cfg.targetSdk + "\" />\n" +
                "  <application\n" +
                "      android:label=\"" + escapeXml(cfg.appName) + "\"\n" +
                "      android:icon=\"@drawable/ic_nunu\"\n" +
                "      android:theme=\"@android:style/Theme.DeviceDefault.NoActionBar\">\n" +
                "    <activity android:name=\"" + pkg + ".MainActivity\" android:exported=\"true\">\n" +
                "      <intent-filter>\n" +
                "        <action android:name=\"android.intent.action.MAIN\" />\n" +
                "        <category android:name=\"android.intent.category.LAUNCHER\" />\n" +
                "      </intent-filter>\n" +
                "    </activity>\n" +
                "  </application>\n" +
                "</manifest>\n"
            );

            // 2. Icon & colors
            writeText(new File(drawableDir, "ic_nunu.xml"),
                "<vector xmlns:android=\"http://schemas.android.com/apk/res/android\"\n" +
                "    android:width=\"108dp\" android:height=\"108dp\"\n" +
                "    android:viewportWidth=\"108\" android:viewportHeight=\"108\">\n" +
                "  <path android:fillColor=\"#222229\" android:pathData=\"M0,0h108v108h-108z\"/>\n" +
                "  <path android:fillColor=\"#A78BFA\" android:pathData=\"M28,28h14l24,34v-34h14v52h-14l-24,-34v34h-14z\"/>\n" +
                "</vector>\n"
            );
            writeText(new File(valuesDir, "strings.xml"),
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                "<resources><string name=\"app_name\">" + escapeXml(cfg.appName) + "</string></resources>\n"
            );

            // 3. Copy entry .nni and optional extra assets
            Files.copy(cfg.entryNni.toPath(), new File(assetsDir, "main.nni").toPath(), StandardCopyOption.REPLACE_EXISTING);
            if (cfg.extraAssetsDir != null && cfg.extraAssetsDir.isDirectory()) {
                copyDir(cfg.extraAssetsDir, assetsDir);
            }

            // 4. Copy Nunu runtime Java sources (pure Java, no Android deps)
            File nunuJavaRoot = new File(cfg.nunuRoot, "app/src/main/java");
            copyFile(new File(nunuJavaRoot, "com/lp/nunu/runtime/NunuSubsetRunner.java"),
                     new File(srcDir, "com/lp/nunu/runtime/NunuSubsetRunner.java"));
            copyFile(new File(nunuJavaRoot, "com/lp/nunu/host/MimiBridge.java"),
                     new File(srcDir, "com/lp/nunu/host/MimiBridge.java"));
            copyFile(new File(nunuJavaRoot, "com/lp/nunu/host/NunuHost.java"),
                     new File(srcDir, "com/lp/nunu/host/NunuHost.java"));

            // 5. Generate MainActivity.java that runs assets/app/main.nni via NunuSubsetRunner
            String pkgPath = pkg.replace('.', '/');
            File mainActivity = new File(srcDir, pkgPath + "/MainActivity.java");
            String editionBadge = cfg.isSelfHost ? "Nunu Self-Host v5.6.0" : "Nunu Java v5.6.0";
            writeText(mainActivity, generateMainActivity(pkg, cfg.appName, editionBadge));

            // 6. Compile resources with aapt2
            File compiledResZip = new File(work, "compiled_res.zip");
            run(Arrays.asList(aapt2.getAbsolutePath(), "compile", "--dir", resDir.getAbsolutePath(), "-o", compiledResZip.getAbsolutePath()), work);

            // 7. Link base APK + generate R.java
            File baseApk = new File(work, "base.apk");
            File genDir = new File(work, "gen");
            genDir.mkdirs();
            run(Arrays.asList(
                aapt2.getAbsolutePath(), "link",
                "-o", baseApk.getAbsolutePath(),
                "-I", androidJar.getAbsolutePath(),
                "--manifest", manifest.getAbsolutePath(),
                "--java", genDir.getAbsolutePath(),
                "-A", new File(work, "assets").getAbsolutePath(),
                compiledResZip.getAbsolutePath()
            ), work);

            // 8. Compile Java sources with javac
            List<String> javaFiles = new ArrayList<>();
            collectFiles(srcDir, ".java", javaFiles);
            collectFiles(genDir, ".java", javaFiles);
            List<String> javacCmd = new ArrayList<>();
            javacCmd.add("javac");
            javacCmd.add("--release");
            javacCmd.add("11");
            javacCmd.add("-cp");
            javacCmd.add(androidJar.getAbsolutePath());
            javacCmd.add("-d");
            javacCmd.add(classesDir.getAbsolutePath());
            javacCmd.addAll(javaFiles);
            run(javacCmd, work);

            // 9. Convert classes to classes.dex using d8
            List<String> classFiles = new ArrayList<>();
            collectFiles(classesDir, ".class", classFiles);
            List<String> d8Cmd = new ArrayList<>();
            d8Cmd.add(d8.getAbsolutePath());
            d8Cmd.add("--lib");
            d8Cmd.add(androidJar.getAbsolutePath());
            d8Cmd.add("--min-api");
            d8Cmd.add(String.valueOf(cfg.minSdk));
            d8Cmd.add("--output");
            d8Cmd.add(dexDir.getAbsolutePath());
            d8Cmd.addAll(classFiles);
            run(d8Cmd, work);

            // 10. Inject classes.dex into base.apk
            File unsignedApk = new File(work, "unsigned.apk");
            addDexToApk(baseApk, new File(dexDir, "classes.dex"), unsignedApk);

            // 11. Align APK
            File alignedApk = new File(work, "aligned.apk");
            run(Arrays.asList(zipalign.getAbsolutePath(), "-f", "-p", "4", unsignedApk.getAbsolutePath(), alignedApk.getAbsolutePath()), work);

            // 12. Ensure debug keystore & sign with apksigner
            File ks = new File(work, "nunu-debug.keystore");
            run(Arrays.asList(
                "keytool", "-genkeypair", "-v",
                "-keystore", ks.getAbsolutePath(),
                "-alias", "nunu",
                "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "10000",
                "-storepass", "android", "-keypass", "android",
                "-dname", "CN=Nunu App,O=Nunu,C=VN"
            ), work);

            File outParent = cfg.outputApk.getParentFile();
            if (outParent != null && !outParent.exists()) outParent.mkdirs();
            run(Arrays.asList(
                apksigner.getAbsolutePath(), "sign",
                "--ks", ks.getAbsolutePath(),
                "--ks-key-alias", "nunu",
                "--ks-pass", "pass:android",
                "--key-pass", "pass:android",
                "--out", cfg.outputApk.getAbsolutePath(),
                alignedApk.getAbsolutePath()
            ), work);
        } finally {
            deleteRecursive(work);
        }
    }

    private static String generateMainActivity(String pkg, String appName, String badge) {
        return
            "package " + pkg + ";\n\n" +
            "import android.app.Activity;\n" +
            "import android.content.SharedPreferences;\n" +
            "import android.graphics.Color;\n" +
            "import android.graphics.Typeface;\n" +
            "import android.graphics.drawable.GradientDrawable;\n" +
            "import android.os.Bundle;\n" +
            "import android.view.Gravity;\n" +
            "import android.view.View;\n" +
            "import android.view.ViewGroup;\n" +
            "import android.widget.Button;\n" +
            "import android.widget.EditText;\n" +
            "import android.widget.FrameLayout;\n" +
            "import android.widget.HorizontalScrollView;\n" +
            "import android.widget.LinearLayout;\n" +
            "import android.widget.ScrollView;\n" +
            "import android.widget.TextView;\n" +
            "import android.widget.Toast;\n" +
            "import com.lp.nunu.runtime.NunuSubsetRunner;\n" +
            "import java.io.ByteArrayOutputStream;\n" +
            "import java.io.File;\n" +
            "import java.io.FileInputStream;\n" +
            "import java.io.FileOutputStream;\n" +
            "import java.io.IOException;\n" +
            "import java.io.InputStream;\n" +
            "import java.nio.charset.StandardCharsets;\n" +
            "import java.util.Arrays;\n\n" +
            "public class MainActivity extends Activity {\n" +
            "  private static final String PREFS = \"nunu_studio_prefs\";\n" +
            "  private static final String KEY_SETUP = \"setup_done\";\n" +
            "  private static final String KEY_WS = \"workspace_name\";\n\n" +
            "  private SharedPreferences prefs;\n" +
            "  private File wsRoot;\n" +
            "  private File currentFile;\n" +
            "  private boolean menuOpen = false;\n" +
            "  private String activeTab = \"editor\";\n\n" +
            "  private LinearLayout menuBar;\n" +
            "  private FrameLayout contentFrame;\n" +
            "  private View setupView, editorView, filesView, cliView, pluginsView;\n\n" +
            "  private TextView fileBadge, outputView, filesTreeView, cliOutput;\n" +
            "  private EditText editorInput, cliInput, plugNameInput, plugVerInput, plugCodeInput, wsNameInput;\n" +
            "  private LinearLayout pluginsListBox;\n\n" +
            "  @Override\n" +
            "  protected void onCreate(Bundle savedInstanceState) {\n" +
            "    super.onCreate(savedInstanceState);\n" +
            "    prefs = getSharedPreferences(PREFS, MODE_PRIVATE);\n" +
            "    wsRoot = new File(getFilesDir(), \"nunu_workspace\");\n\n" +
            "    LinearLayout root = new LinearLayout(this);\n" +
            "    root.setOrientation(LinearLayout.VERTICAL);\n" +
            "    root.setBackgroundColor(Color.parseColor(\"#101014\"));\n\n" +
            "    root.addView(buildTopBar());\n" +
            "    menuBar = buildMenuBar();\n" +
            "    menuBar.setVisibility(View.VISIBLE);\n" +
            "    \n\n" +
            "    contentFrame = new FrameLayout(this);\n" +
            "    root.addView(contentFrame, new LinearLayout.LayoutParams(\n" +
            "        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));\n\n" +
            "    root.addView(menuBar);\n" +
            "    root.setFitsSystemWindows(true);\n" +
            "    getWindow().setStatusBarColor(Color.parseColor(\"#17171C\"));\n" +
            "    getWindow().setNavigationBarColor(Color.parseColor(\"#17171C\"));\n" +
            "    getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);\n" +
            "    setupView = buildSetupView();\n" +
            "    editorView = buildEditorView();\n" +
            "    filesView = buildFilesView();\n" +
            "    cliView = buildCliView();\n" +
            "    pluginsView = buildPluginsView();\n\n" +
            "    contentFrame.addView(setupView);\n" +
            "    contentFrame.addView(editorView);\n" +
            "    contentFrame.addView(filesView);\n" +
            "    contentFrame.addView(cliView);\n" +
            "    contentFrame.addView(pluginsView);\n\n" +
            "    setContentView(root);\n\n" +
            "    if (!prefs.getBoolean(KEY_SETUP, false) || !wsRoot.exists()) {\n" +
            "      switchTab(\"setup\");\n" +
            "    } else {\n" +
            "      ensureWorkspaceStructure(prefs.getString(KEY_WS, \"MyNunuProject\"));\n" +
            "      openFile(new File(wsRoot, \"projects/hello_app/main.nni\"));\n" +
            "      switchTab(\"editor\");\n" +
            "    }\n" +
            "  }\n\n" +
            "  private GradientDrawable card(String fill, String stroke, int radius) {\n" +
            "    GradientDrawable d = new GradientDrawable();\n" +
            "    d.setColor(Color.parseColor(fill));\n" +
            "    d.setCornerRadius(dp(radius * 2 / 3));\n" +
            "    if (stroke != null) d.setStroke(dp(1), Color.parseColor(stroke));\n" +
            "    return d;\n" +
            "  }\n\n" +
            "  private Button pillBtn(String label, String bg, String fg) {\n" +
            "    Button b = new Button(this);\n" +
            "    b.setText(label);\n" +
            "    b.setAllCaps(false);\n" +
            "    b.setTextSize(12f);\n" +
            "    b.setTextColor(Color.parseColor(fg));\n" +
            "    b.setStateListAnimator(null);\n" +
            "    b.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF), card(bg, null, 18), null));\n" +
            "    b.setPadding(dp(14), dp(6), dp(14), dp(6));\n" +
            "    b.setMinimumHeight(dp(40));\n" +
            "    b.setMinHeight(dp(40));\n" +
            "    b.setMinWidth(0);\n" +
            "    b.setMinimumWidth(0);\n" +
            "    return b;\n" +
            "  }\n\n" +
            "  private LinearLayout buildTopBar() {\n" +
            "    LinearLayout bar = new LinearLayout(this);\n" +
            "    bar.setOrientation(LinearLayout.HORIZONTAL);\n" +
            "    bar.setGravity(Gravity.CENTER_VERTICAL);\n" +
            "    bar.setBackgroundColor(Color.parseColor(\"#17171C\"));\n" +
            "    bar.setPadding(dp(12), dp(13), dp(12), dp(13));\n\n" +
            "    \n" +
            "    LinearLayout titleBox = new LinearLayout(this);\n" +
            "    titleBox.setOrientation(LinearLayout.VERTICAL);\n" +
            "    titleBox.setPadding(dp(12), 0, dp(7), 0);\n" +
            "    TextView title = new TextView(this);\n" +
            "    title.setText(\"" + escapeJava(appName) + "\");\n" +
            "    title.setTextColor(Color.parseColor(\"#F4F4F8\"));\n" +
            "    title.setTextSize(17f);\n" +
            "    title.setTypeface(Typeface.DEFAULT_BOLD);\n" +
            "    TextView sub = new TextView(this);\n" +
            "    sub.setText(\"" + escapeJava(badge) + "\");\n" +
            "    sub.setTextColor(Color.parseColor(\"#A78BFA\"));\n" +
            "    sub.setTextSize(11f);\n" +
            "    titleBox.addView(title);\n" +
            "    titleBox.addView(sub);\n" +
            "    bar.addView(titleBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));\n\n" +
            "    Button saveBtn = pillBtn(\"Lưu\", \"#222229\", \"#EDEDF2\");\n" +
            "    saveBtn.setOnClickListener(v -> saveCurrentFile());\n" +
            "    LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(\n" +
            "        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);\n" +
            "    sp.setMargins(0, 0, dp(6), 0);\n" +
            "    bar.addView(saveBtn, sp);\n\n" +
            "    Button runBtn = pillBtn(\"▶ Chạy\", \"#4ADE80\", \"#06210F\");\n" +
            "    runBtn.setTypeface(Typeface.DEFAULT_BOLD);\n" +
            "    runBtn.setOnClickListener(v -> runCurrentEditor());\n" +
            "    bar.addView(runBtn);\n" +
            "    return bar;\n" +
            "  }\n\n" +
            "  private final java.util.LinkedHashMap<String, Button> tabBtns = new java.util.LinkedHashMap<>();\n" +
            "\n" +
            "  private int dp(int v) {\n" +
            "    return Math.round(v * getResources().getDisplayMetrics().density);\n" +
            "  }\n" +
            "\n" +
            "  private LinearLayout buildMenuBar() {\n" +
            "    LinearLayout row = new LinearLayout(this);\n" +
            "    row.setBackgroundColor(Color.parseColor(\"#17171C\"));\n" +
            "    row.setPadding(dp(6), dp(8), dp(6), dp(8));\n" +
            "    String[][] tabs = {{\"editor\", \"✎\\nCode\"}, {\"files\", \"▤\\nTệp\"}, {\"cli\", \"›_\\nTerCLI\"}, {\"plugins\", \"✦\\nPlugin\"}, {\"setup\", \"⚙\\nSetup\"}};\n" +
            "    for (String[] t : tabs) {\n" +
            "      Button b = pillBtn(t[1], \"#17171C\", \"#9A9AA8\");\n" +
            "      final String id = t[0];\n" +
            "      b.setPadding(0, dp(4), 0, dp(4));\n" +
            "      b.setOnClickListener(v -> switchTab(id));\n" +
            "      tabBtns.put(id, b);\n" +
            "      row.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));\n" +
            "    }\n" +
            "    return row;\n" +
            "  }\n" +
            "\n" +
            "  private View buildKeyRow() {\n" +
            "    HorizontalScrollView hs = new HorizontalScrollView(this);\n" +
            "    hs.setHorizontalScrollBarEnabled(false);\n" +
            "    LinearLayout row = new LinearLayout(this);\n" +
            "    String[] keys = {\"⇥\", \"{\", \"}\", \"(\", \")\", \"\\\"\", \"=\", \"+\", \"#\", \"[\", \"]\", \"print \", \"fn \", \"if \", \"while \"};\n" +
            "    for (String k : keys) {\n" +
            "      Button b = pillBtn(k.trim(), \"#222229\", \"#EDEDF2\");\n" +
            "      final String ins = k.equals(\"⇥\") ? \"  \" : k;\n" +
            "      b.setMinWidth(dp(44));\n" +
            "      b.setMinimumWidth(dp(44));\n" +
            "      b.setOnClickListener(v -> {\n" +
            "        int from = Math.max(0, editorInput.getSelectionStart());\n" +
            "        int to = Math.max(0, editorInput.getSelectionEnd());\n" +
            "        editorInput.getText().replace(Math.min(from, to), Math.max(from, to), ins);\n" +
            "      });\n" +
            "      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(\n" +
            "          ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);\n" +
            "      lp.setMargins(0, 0, dp(6), 0);\n" +
            "      row.addView(b, lp);\n" +
            "    }\n" +
            "    hs.addView(row);\n" +
            "    return hs;\n" +
            "  }\n" +
            "  private void switchTab(String tab) {\n" +
            "    activeTab = tab;\n" +
            "    setupView.setVisibility(\"setup\".equals(tab) ? View.VISIBLE : View.GONE);\n" +
            "    editorView.setVisibility(\"editor\".equals(tab) ? View.VISIBLE : View.GONE);\n" +
            "    filesView.setVisibility(\"files\".equals(tab) ? View.VISIBLE : View.GONE);\n" +
            "    cliView.setVisibility(\"cli\".equals(tab) ? View.VISIBLE : View.GONE);\n" +
            "    pluginsView.setVisibility(\"plugins\".equals(tab) ? View.VISIBLE : View.GONE);\n" +
            "    menuBar.setVisibility(\"setup\".equals(tab) && !prefs.getBoolean(KEY_SETUP, false) ? View.GONE : View.VISIBLE);\n" +
            "    for (java.util.Map.Entry<String, Button> e : tabBtns.entrySet()) {\n" +
            "      boolean on = e.getKey().equals(tab);\n" +
            "      e.getValue().setBackground(card(on ? \"#2E2850\" : \"#17171C\", null, 16));\n" +
            "      e.getValue().setTextColor(Color.parseColor(on ? \"#B9A8FF\" : \"#9A9AA8\"));\n" +
            "    }\n" +
            "    if (\"files\".equals(tab)) refreshFilesTree();\n" +
            "    if (\"plugins\".equals(tab)) refreshPluginsList();\n" +
            "  }\n\n" +
            "  private View buildSetupView() {\n" +
            "    ScrollView sv = new ScrollView(this);\n" +
            "    LinearLayout box = new LinearLayout(this);\n" +
            "    box.setOrientation(LinearLayout.VERTICAL);\n" +
            "    box.setPadding(dp(17), dp(19), dp(17), dp(19));\n\n" +
            "    LinearLayout cardBox = new LinearLayout(this);\n" +
            "    cardBox.setOrientation(LinearLayout.VERTICAL);\n" +
            "    cardBox.setBackground(card(\"#17171C\", \"#222229\", 24));\n" +
            "    cardBox.setPadding(dp(17), dp(17), dp(17), dp(17));\n\n" +
            "    TextView h = new TextView(this);\n" +
            "    h.setText(\"Thiết lập Nunu Studio lần đầu\");\n" +
            "    h.setTextColor(Color.parseColor(\"#F4F4F8\"));\n" +
            "    h.setTextSize(20f);\n" +
            "    h.setTypeface(Typeface.DEFAULT_BOLD);\n" +
            "    cardBox.addView(h);\n\n" +
            "    TextView d = new TextView(this);\n" +
            "    d.setText(\"Khởi tạo cấu trúc thư mục dự án, trình thông dịch Nunu, TerCLI và kho plugin trên thiết bị.\");\n" +
            "    d.setTextColor(Color.parseColor(\"#9A9AA8\"));\n" +
            "    d.setTextSize(13f);\n" +
            "    d.setPadding(0, dp(6), 0, dp(12));\n" +
            "    cardBox.addView(d);\n\n" +
            "    TextView lbl = new TextView(this);\n" +
            "    lbl.setText(\"Tên không gian làm việc (Workspace):\");\n" +
            "    lbl.setTextColor(Color.parseColor(\"#D2D2DC\"));\n" +
            "    lbl.setTextSize(12f);\n" +
            "    cardBox.addView(lbl);\n\n" +
            "    wsNameInput = new EditText(this);\n" +
            "    wsNameInput.setText(prefs.getString(KEY_WS, \"MyNunuProject\"));\n" +
            "    wsNameInput.setTextColor(Color.parseColor(\"#F4F4F8\"));\n" +
            "    wsNameInput.setBackground(card(\"#222229\", \"#34343F\", 14));\n" +
            "    wsNameInput.setPadding(dp(12), dp(10), dp(12), dp(10));\n" +
            "    LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(\n" +
            "        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);\n" +
            "    ip.setMargins(0, dp(5), 0, dp(12));\n" +
            "    cardBox.addView(wsNameInput, ip);\n\n" +
            "    TextView treeLbl = new TextView(this);\n" +
            "    treeLbl.setText(\"Cấu trúc thư mục sẽ được tạo:\\n\" +\n" +
            "        \"  nunu_workspace/\\n\" +\n" +
            "        \"  ├── projects/hello_app/main.nni\\n\" +\n" +
            "        \"  ├── projects/hello_app/lib/\\n\" +\n" +
            "        \"  ├── projects/hello_app/assets/\\n\" +\n" +
            "        \"  ├── plugins/\\n\" +\n" +
            "        \"  ├── build/\\n\" +\n" +
            "        \"  └── docs/README.txt\");\n" +
            "    treeLbl.setTextColor(Color.parseColor(\"#A78BFA\"));\n" +
            "    treeLbl.setTypeface(Typeface.MONOSPACE);\n" +
            "    treeLbl.setTextSize(12f);\n" +
            "    treeLbl.setBackground(card(\"#101014\", \"#222229\", 16));\n" +
            "    treeLbl.setPadding(dp(12), dp(11), dp(12), dp(11));\n" +
            "    cardBox.addView(treeLbl);\n\n" +
            "    Button finishBtn = pillBtn(\"Hoàn tất Setup & Mở Editor\", \"#A78BFA\", \"#1B1035\");\n" +
            "    finishBtn.setTypeface(Typeface.DEFAULT_BOLD);\n" +
            "    finishBtn.setTextSize(14f);\n" +
            "    finishBtn.setPadding(dp(14), dp(12), dp(14), dp(12));\n" +
            "    finishBtn.setOnClickListener(v -> {\n" +
            "      String ws = wsNameInput.getText().toString().trim();\n" +
            "      if (ws.isEmpty()) ws = \"MyNunuProject\";\n" +
            "      ensureWorkspaceStructure(ws);\n" +
            "      prefs.edit().putBoolean(KEY_SETUP, true).putString(KEY_WS, ws).apply();\n" +
            "      openFile(new File(wsRoot, \"projects/hello_app/main.nni\"));\n" +
            "      Toast.makeText(this, \"Setup hoàn tất!\", Toast.LENGTH_SHORT).show();\n" +
            "      switchTab(\"editor\");\n" +
            "    });\n" +
            "    LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(\n" +
            "        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);\n" +
            "    bp.setMargins(0, dp(14), 0, 0);\n" +
            "    cardBox.addView(finishBtn, bp);\n\n" +
            "    box.addView(cardBox);\n" +
            "    sv.addView(box);\n" +
            "    return sv;\n" +
            "  }\n\n" +
            "  private View buildEditorView() {\n" +
            "    LinearLayout box = new LinearLayout(this);\n" +
            "    box.setOrientation(LinearLayout.VERTICAL);\n" +
            "    box.setPadding(dp(11), dp(10), dp(11), dp(11));\n\n" +
            "    LinearLayout infoRow = new LinearLayout(this);\n" +
            "    infoRow.setOrientation(LinearLayout.HORIZONTAL);\n" +
            "    infoRow.setGravity(Gravity.CENTER_VERTICAL);\n" +
            "    fileBadge = new TextView(this);\n" +
            "    fileBadge.setText(\"projects/hello_app/main.nni\");\n" +
            "    fileBadge.setTextColor(Color.parseColor(\"#A78BFA\"));\n" +
            "    fileBadge.setTypeface(Typeface.MONOSPACE);\n" +
            "    fileBadge.setTextSize(12f);\n" +
            "    infoRow.addView(fileBadge, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));\n\n" +
            "    Button newBtn = pillBtn(\"+ File mới\", \"#222229\", \"#D2D2DC\");\n" +
            "    newBtn.setOnClickListener(v -> {\n" +
            "      File nf = new File(wsRoot, \"projects/hello_app/app_\" + (System.currentTimeMillis() % 1000) + \".nni\");\n" +
            "      writeFile(nf, \"# File Nunu moi\\nprint \\\"Xin chao tu file moi!\\\"\\n\");\n" +
            "      openFile(nf);\n" +
            "      Toast.makeText(this, \"Đã tạo: \" + nf.getName(), Toast.LENGTH_SHORT).show();\n" +
            "    });\n" +
            "    infoRow.addView(newBtn);\n" +
            "    box.addView(infoRow);\n\n" +
            "    editorInput = new EditText(this);\n" +
            "    editorInput.setGravity(Gravity.TOP | Gravity.START);\n" +
            "    editorInput.setTypeface(Typeface.MONOSPACE);\n" +
            "    editorInput.setTextSize(13f);\n" +
            "    editorInput.setTextColor(Color.parseColor(\"#F4F4F8\"));\n" +
            "    editorInput.setBackground(card(\"#17171C\", \"#222229\", 18));\n" +
            "    editorInput.setPadding(dp(13), dp(12), dp(13), dp(12));\n" +
            "    LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(\n" +
            "        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.3f);\n" +
            "    ep.setMargins(0, dp(7), 0, dp(7));\n" +
            "    box.addView(editorInput, ep);\n\n" +
            "    box.addView(buildKeyRow());\n" +
            "    TextView outLbl = new TextView(this);\n" +
            "    outLbl.setText(\"Kết quả chạy (Console Output)\");\n" +
            "    outLbl.setTextColor(Color.parseColor(\"#9A9AA8\"));\n" +
            "    outLbl.setTextSize(11f);\n" +
            "    outLbl.setPadding(dp(4), 0, 0, dp(4));\n" +
            "    box.addView(outLbl);\n\n" +
            "    ScrollView outScroll = new ScrollView(this);\n" +
            "    outScroll.setBackground(card(\"#141419\", \"#222229\", 18));\n" +
            "    outputView = new TextView(this);\n" +
            "    outputView.setTypeface(Typeface.MONOSPACE);\n" +
            "    outputView.setTextSize(12f);\n" +
            "    outputView.setTextColor(Color.parseColor(\"#B7F5C9\"));\n" +
            "    outputView.setPadding(dp(12), dp(10), dp(12), dp(10));\n" +
            "    outputView.setText(\"Bấm '▶ Chạy' để thực thi code Nunu...\");\n" +
            "    outScroll.addView(outputView);\n" +
            "    box.addView(outScroll, new LinearLayout.LayoutParams(\n" +
            "        ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.9f));\n" +
            "    return box;\n" +
            "  }\n\n" +
            "  private View buildFilesView() {\n" +
            "    LinearLayout box = new LinearLayout(this);\n" +
            "    box.setOrientation(LinearLayout.VERTICAL);\n" +
            "    box.setPadding(dp(12), dp(12), dp(12), dp(12));\n\n" +
            "    LinearLayout top = new LinearLayout(this);\n" +
            "    top.setOrientation(LinearLayout.HORIZONTAL);\n" +
            "    top.setGravity(Gravity.CENTER_VERTICAL);\n" +
            "    TextView h = new TextView(this);\n" +
            "    h.setText(\"Cấu trúc thư mục dự án\");\n" +
            "    h.setTextColor(Color.parseColor(\"#F4F4F8\"));\n" +
            "    h.setTextSize(16f);\n" +
            "    h.setTypeface(Typeface.DEFAULT_BOLD);\n" +
            "    top.addView(h, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));\n\n" +
            "    Button refBtn = pillBtn(\"Làm mới\", \"#222229\", \"#A78BFA\");\n" +
            "    refBtn.setOnClickListener(v -> refreshFilesTree());\n" +
            "    top.addView(refBtn);\n" +
            "    box.addView(top);\n\n" +
            "    ScrollView sv = new ScrollView(this);\n" +
            "    sv.setBackground(card(\"#17171C\", \"#222229\", 18));\n" +
            "    filesTreeView = new TextView(this);\n" +
            "    filesTreeView.setTypeface(Typeface.MONOSPACE);\n" +
            "    filesTreeView.setTextSize(12.5f);\n" +
            "    filesTreeView.setTextColor(Color.parseColor(\"#EDEDF2\"));\n" +
            "    filesTreeView.setPadding(dp(13), dp(12), dp(13), dp(12));\n" +
            "    sv.addView(filesTreeView);\n" +
            "    LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(\n" +
            "        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);\n" +
            "    sp.setMargins(0, dp(8), 0, 0);\n" +
            "    box.addView(sv, sp);\n" +
            "    return box;\n" +
            "  }\n\n" +
            "  private View buildCliView() {\n" +
            "    LinearLayout box = new LinearLayout(this);\n" +
            "    box.setOrientation(LinearLayout.VERTICAL);\n" +
            "    box.setPadding(dp(11), dp(11), dp(11), dp(11));\n\n" +
            "    TextView h = new TextView(this);\n" +
            "    h.setText(\"TerCLI — Nunu Terminal\");\n" +
            "    h.setTextColor(Color.parseColor(\"#A78BFA\"));\n" +
            "    h.setTypeface(Typeface.MONOSPACE);\n" +
            "    h.setTextSize(14f);\n" +
            "    h.setTypeface(Typeface.DEFAULT_BOLD);\n" +
            "    box.addView(h);\n\n" +
            "    ScrollView sv = new ScrollView(this);\n" +
            "    sv.setBackground(card(\"#0B0B0E\", \"#222229\", 18));\n" +
            "    cliOutput = new TextView(this);\n" +
            "    cliOutput.setTypeface(Typeface.MONOSPACE);\n" +
            "    cliOutput.setTextSize(12f);\n" +
            "    cliOutput.setTextColor(Color.parseColor(\"#9BE8B0\"));\n" +
            "    cliOutput.setPadding(dp(12), dp(11), dp(12), dp(11));\n" +
            "    cliOutput.setText(\"Nunu TerCLI v5.6.0\\nGõ 'help' để xem danh sách lệnh.\\n\");\n" +
            "    sv.addView(cliOutput);\n" +
            "    LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(\n" +
            "        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);\n" +
            "    sp.setMargins(0, dp(7), 0, dp(7));\n" +
            "    box.addView(sv, sp);\n\n" +
            "    LinearLayout row = new LinearLayout(this);\n" +
            "    row.setOrientation(LinearLayout.HORIZONTAL);\n" +
            "    cliInput = new EditText(this);\n" +
            "    cliInput.setHint(\"ls | cat | run | new | plugins | help\");\n" +
            "    cliInput.setHintTextColor(Color.parseColor(\"#5C5C68\"));\n" +
            "    cliInput.setTextColor(Color.parseColor(\"#F4F4F8\"));\n" +
            "    cliInput.setTypeface(Typeface.MONOSPACE);\n" +
            "    cliInput.setSingleLine(true);\n" +
            "    cliInput.setBackground(card(\"#17171C\", \"#34343F\", 14));\n" +
            "    cliInput.setPadding(dp(11), dp(8), dp(11), dp(8));\n" +
            "    row.addView(cliInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));\n\n" +
            "    Button sendBtn = pillBtn(\"Gửi\", \"#A78BFA\", \"#1B1035\");\n" +
            "    sendBtn.setOnClickListener(v -> {\n" +
            "      String cmd = cliInput.getText().toString().trim();\n" +
            "      if (!cmd.isEmpty()) {\n" +
            "        execCli(cmd);\n" +
            "        cliInput.setText(\"\");\n" +
            "      }\n" +
            "    });\n" +
            "    LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(\n" +
            "        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);\n" +
            "    bp.setMargins(dp(6), 0, 0, 0);\n" +
            "    row.addView(sendBtn, bp);\n" +
            "    box.addView(row);\n" +
            "    return box;\n" +
            "  }\n\n" +
            "  private View buildPluginsView() {\n" +
            "    ScrollView sv = new ScrollView(this);\n" +
            "    LinearLayout box = new LinearLayout(this);\n" +
            "    box.setOrientation(LinearLayout.VERTICAL);\n" +
            "    box.setPadding(dp(12), dp(12), dp(12), dp(12));\n\n" +
            "    LinearLayout form = new LinearLayout(this);\n" +
            "    form.setOrientation(LinearLayout.VERTICAL);\n" +
            "    form.setBackground(card(\"#17171C\", \"#222229\", 20));\n" +
            "    form.setPadding(dp(13), dp(13), dp(13), dp(13));\n\n" +
            "    TextView h = new TextView(this);\n" +
            "    h.setText(\"Trình cài đặt Plugin (.nni / .nplug)\");\n" +
            "    h.setTextColor(Color.parseColor(\"#F4F4F8\"));\n" +
            "    h.setTextSize(15f);\n" +
            "    h.setTypeface(Typeface.DEFAULT_BOLD);\n" +
            "    form.addView(h);\n\n" +
            "    plugNameInput = new EditText(this);\n" +
            "    plugNameInput.setHint(\"Tên plugin (vd: math-helper)\");\n" +
            "    plugNameInput.setHintTextColor(Color.parseColor(\"#74747F\"));\n" +
            "    plugNameInput.setTextColor(Color.parseColor(\"#F4F4F8\"));\n" +
            "    plugNameInput.setBackground(card(\"#222229\", \"#34343F\", 12));\n" +
            "    plugNameInput.setPadding(dp(10), dp(7), dp(10), dp(7));\n" +
            "    LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(\n" +
            "        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);\n" +
            "    lp1.setMargins(0, dp(7), 0, dp(5));\n" +
            "    form.addView(plugNameInput, lp1);\n\n" +
            "    plugVerInput = new EditText(this);\n" +
            "    plugVerInput.setHint(\"Phiên bản (vd: 1.0.0)\");\n" +
            "    plugVerInput.setHintTextColor(Color.parseColor(\"#74747F\"));\n" +
            "    plugVerInput.setTextColor(Color.parseColor(\"#F4F4F8\"));\n" +
            "    plugVerInput.setBackground(card(\"#222229\", \"#34343F\", 12));\n" +
            "    plugVerInput.setPadding(dp(10), dp(7), dp(10), dp(7));\n" +
            "    form.addView(plugVerInput);\n\n" +
            "    plugCodeInput = new EditText(this);\n" +
            "    plugCodeInput.setHint(\"Mã nguồn Entry.nni (tùy chọn)\");\n" +
            "    plugCodeInput.setHintTextColor(Color.parseColor(\"#74747F\"));\n" +
            "    plugCodeInput.setTextColor(Color.parseColor(\"#F4F4F8\"));\n" +
            "    plugCodeInput.setTypeface(Typeface.MONOSPACE);\n" +
            "    plugCodeInput.setMinLines(3);\n" +
            "    plugCodeInput.setBackground(card(\"#222229\", \"#34343F\", 12));\n" +
            "    plugCodeInput.setPadding(dp(10), dp(7), dp(10), dp(7));\n" +
            "    LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(\n" +
            "        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);\n" +
            "    lp2.setMargins(0, dp(5), 0, dp(7));\n" +
            "    form.addView(plugCodeInput, lp2);\n\n" +
            "    Button installBtn = pillBtn(\"Cài đặt Plugin\", \"#4ADE80\", \"#06210F\");\n" +
            "    installBtn.setTypeface(Typeface.DEFAULT_BOLD);\n" +
            "    installBtn.setOnClickListener(v -> {\n" +
            "      String name = plugNameInput.getText().toString().trim();\n" +
            "      String ver = plugVerInput.getText().toString().trim();\n" +
            "      String code = plugCodeInput.getText().toString();\n" +
            "      if (name.isEmpty()) { Toast.makeText(this, \"Nhập tên plugin\", Toast.LENGTH_SHORT).show(); return; }\n" +
            "      if (ver.isEmpty()) ver = \"1.0.0\";\n" +
            "      if (code.trim().isEmpty()) code = \"print \\\"Plugin \" + name + \" v\" + ver + \" ready!\\\"\\n\";\n" +
            "      installPlugin(name, ver, code);\n" +
            "      plugNameInput.setText(\"\");\n" +
            "      plugVerInput.setText(\"\");\n" +
            "      plugCodeInput.setText(\"\");\n" +
            "      refreshPluginsList();\n" +
            "    });\n" +
            "    form.addView(installBtn);\n" +
            "    box.addView(form);\n\n" +
            "    TextView listLbl = new TextView(this);\n" +
            "    listLbl.setText(\"Plugin đã cài đặt\");\n" +
            "    listLbl.setTextColor(Color.parseColor(\"#9A9AA8\"));\n" +
            "    listLbl.setTextSize(12f);\n" +
            "    listLbl.setPadding(dp(4), dp(13), 0, dp(5));\n" +
            "    box.addView(listLbl);\n\n" +
            "    pluginsListBox = new LinearLayout(this);\n" +
            "    pluginsListBox.setOrientation(LinearLayout.VERTICAL);\n" +
            "    box.addView(pluginsListBox);\n\n" +
            "    sv.addView(box);\n" +
            "    return sv;\n" +
            "  }\n\n" +
            "  private void ensureWorkspaceStructure(String wsName) {\n" +
            "    String[] dirs = {\n" +
            "      \"projects/hello_app/lib\",\n" +
            "      \"projects/hello_app/assets\",\n" +
            "      \"plugins\",\n" +
            "      \"build\",\n" +
            "      \"docs\"\n" +
            "    };\n" +
            "    for (String d : dirs) new File(wsRoot, d).mkdirs();\n" +
            "    File mainFile = new File(wsRoot, \"projects/hello_app/main.nni\");\n" +
            "    if (!mainFile.exists()) {\n" +
            "      String initial = \"\";\n" +
            "      try { initial = readAsset(\"app/main.nni\"); } catch (IOException ignored) { }\n" +
            "      if (initial.isEmpty()) initial = \"print \\\"Xin chao Nunu Studio!\\\"\\n\";\n" +
            "      writeFile(mainFile, initial);\n" +
            "    }\n" +
            "    File readme = new File(wsRoot, \"docs/README.txt\");\n" +
            "    if (!readme.exists()) {\n" +
            "      writeFile(readme, \"Workspace: \" + wsName + \"\\nTao boi Nunu Studio v5.6.0\\n\");\n" +
            "    }\n" +
            "  }\n\n" +
            "  private void openFile(File f) {\n" +
            "    currentFile = f;\n" +
            "    String rel = f.getAbsolutePath().replace(wsRoot.getAbsolutePath() + \"/\", \"\");\n" +
            "    fileBadge.setText(rel);\n" +
            "    editorInput.setText(readFile(f));\n" +
            "  }\n\n" +
            "  private void saveCurrentFile() {\n" +
            "    if (currentFile == null) return;\n" +
            "    writeFile(currentFile, editorInput.getText().toString());\n" +
            "    Toast.makeText(this, \"Đã lưu: \" + currentFile.getName(), Toast.LENGTH_SHORT).show();\n" +
            "  }\n\n" +
            "  private void runCurrentEditor() {\n" +
            "    saveCurrentFile();\n" +
            "    switchTab(\"editor\");\n" +
            "    outputView.setText(executeNunu(editorInput.getText().toString()));\n" +
            "  }\n\n" +
            "  private String executeNunu(String source) {\n" +
            "    StringBuilder sb = new StringBuilder();\n" +
            "    NunuSubsetRunner runner = new NunuSubsetRunner(\n" +
            "        path -> {\n" +
            "          File f = new File(wsRoot, path);\n" +
            "          if (f.isFile()) return readFile(f);\n" +
            "          return readAsset(path.startsWith(\"app/\") ? path : \"app/\" + path);\n" +
            "        },\n" +
            "        line -> sb.append(line).append('\\n'),\n" +
            "        null\n" +
            "    );\n" +
            "    try {\n" +
            "      runner.execute(source);\n" +
            "    } catch (Throwable t) {\n" +
            "      sb.append(\"[ERROR] \").append(t.getMessage()).append('\\n');\n" +
            "    }\n" +
            "    return sb.length() == 0 ? \"(Không có output)\" : sb.toString();\n" +
            "  }\n\n" +
            "  private void refreshFilesTree() {\n" +
            "    StringBuilder sb = new StringBuilder();\n" +
            "    sb.append(\"nunu_workspace/\\n\");\n" +
            "    dumpTree(wsRoot, \"\", sb);\n" +
            "    filesTreeView.setText(sb.toString());\n" +
            "  }\n\n" +
            "  private void dumpTree(File dir, String indent, StringBuilder sb) {\n" +
            "    File[] list = dir.listFiles();\n" +
            "    if (list == null) return;\n" +
            "    Arrays.sort(list, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));\n" +
            "    for (int i = 0; i < list.length; i++) {\n" +
            "      File f = list[i];\n" +
            "      String branch = (i == list.length - 1) ? \"└── \" : \"├── \";\n" +
            "      sb.append(indent).append(branch).append(f.getName());\n" +
            "      if (f.isDirectory()) {\n" +
            "        sb.append(\"/\\n\");\n" +
            "        dumpTree(f, indent + (i == list.length - 1 ? \"    \" : \"│   \"), sb);\n" +
            "      } else {\n" +
            "        sb.append(\" (\" + f.length() + \"B)\\n\");\n" +
            "      }\n" +
            "    }\n" +
            "  }\n\n" +
            "  private void installPlugin(String name, String ver, String code) {\n" +
            "    File pdir = new File(wsRoot, \"plugins/\" + name);\n" +
            "    pdir.mkdirs();\n" +
            "    writeFile(new File(pdir, \"manifest.nplug\"), \"name=\" + name + \"\\nversion=\" + ver + \"\\nentry=Entry.nni\\n\");\n" +
            "    writeFile(new File(pdir, \"Entry.nni\"), code);\n" +
            "    Toast.makeText(this, \"Đã cài plugin: \" + name, Toast.LENGTH_SHORT).show();\n" +
            "  }\n\n" +
            "  private void refreshPluginsList() {\n" +
            "    pluginsListBox.removeAllViews();\n" +
            "    File pRoot = new File(wsRoot, \"plugins\");\n" +
            "    File[] list = pRoot.listFiles();\n" +
            "    if (list == null || list.length == 0) {\n" +
            "      TextView empty = new TextView(this);\n" +
            "      empty.setText(\"Chưa có plugin nào được cài.\");\n" +
            "      empty.setTextColor(Color.parseColor(\"#74747F\"));\n" +
            "      empty.setPadding(dp(5), dp(5), dp(5), dp(5));\n" +
            "      pluginsListBox.addView(empty);\n" +
            "      return;\n" +
            "    }\n" +
            "    for (File p : list) {\n" +
            "      if (!p.isDirectory()) continue;\n" +
            "      LinearLayout row = new LinearLayout(this);\n" +
            "      row.setOrientation(LinearLayout.HORIZONTAL);\n" +
            "      row.setGravity(Gravity.CENTER_VERTICAL);\n" +
            "      row.setBackground(card(\"#17171C\", \"#222229\", 16));\n" +
            "      row.setPadding(dp(12), dp(10), dp(12), dp(10));\n" +
            "      TextView name = new TextView(this);\n" +
            "      name.setText(\"📦 \" + p.getName());\n" +
            "      name.setTextColor(Color.parseColor(\"#F4F4F8\"));\n" +
            "      name.setTextSize(14f);\n" +
            "      row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));\n" +
            "      Button runP = pillBtn(\"Chạy\", \"#6D4FD8\", \"#F4F4F8\");\n" +
            "      runP.setOnClickListener(v -> {\n" +
            "        File entry = new File(p, \"Entry.nni\");\n" +
            "        if (entry.isFile()) { openFile(entry); runCurrentEditor(); }\n" +
            "      });\n" +
            "      row.addView(runP);\n" +
            "      Button delP = pillBtn(\"Xóa\", \"#7F1D1D\", \"#FECACA\");\n" +
            "      delP.setOnClickListener(v -> { deleteDir(p); refreshPluginsList(); });\n" +
            "      LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(\n" +
            "          ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);\n" +
            "      dp.setMargins(dp(5), 0, 0, 0);\n" +
            "      row.addView(delP, dp);\n" +
            "      LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(\n" +
            "          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);\n" +
            "      rp.setMargins(0, 0, 0, dp(6));\n" +
            "      pluginsListBox.addView(row, rp);\n" +
            "    }\n" +
            "  }\n\n" +
            "  private void execCli(String line) {\n" +
            "    cliOutput.append(\"nunu$ \" + line + \"\\n\");\n" +
            "    String[] parts = line.split(\"\\\\s+\", 2);\n" +
            "    String cmd = parts[0];\n" +
            "    String arg = parts.length > 1 ? parts[1].trim() : \"\";\n" +
            "    switch (cmd) {\n" +
            "      case \"help\":\n" +
            "        cliOutput.append(\"Lệnh hỗ trợ:\\n  ls [dir]\\n  cat <file>\\n  run <file>\\n  new <file>\\n  mkdir <dir>\\n  rm <file>\\n  plugins\\n  install <name>\\n  pwd\\n  version\\n  clear\\n\");\n" +
            "        break;\n" +
            "      case \"clear\":\n" +
            "        cliOutput.setText(\"\");\n" +
            "        break;\n" +
            "      case \"pwd\":\n" +
            "        cliOutput.append(wsRoot.getAbsolutePath() + \"\\n\");\n" +
            "        break;\n" +
            "      case \"version\":\n" +
            "        cliOutput.append(\"" + escapeJava(badge) + "\\n\");\n" +
            "        break;\n" +
            "      case \"ls\": {\n" +
            "        File d = arg.isEmpty() ? wsRoot : new File(wsRoot, arg);\n" +
            "        String[] names = d.list();\n" +
            "        if (names == null) cliOutput.append(\"Không tìm thấy: \" + arg + \"\\n\");\n" +
            "        else for (String n : names) cliOutput.append(n + \"\\n\");\n" +
            "        break;\n" +
            "      }\n" +
            "      case \"cat\": {\n" +
            "        File f = new File(wsRoot, arg);\n" +
            "        cliOutput.append(f.isFile() ? readFile(f) + \"\\n\" : \"Không tìm thấy file\\n\");\n" +
            "        break;\n" +
            "      }\n" +
            "      case \"run\": {\n" +
            "        File f = new File(wsRoot, arg.isEmpty() ? \"projects/hello_app/main.nni\" : arg);\n" +
            "        cliOutput.append(f.isFile() ? executeNunu(readFile(f)) : \"Không tìm thấy file\\n\");\n" +
            "        break;\n" +
            "      }\n" +
            "      case \"new\": {\n" +
            "        File f = new File(wsRoot, arg);\n" +
            "        if (f.getParentFile() != null) f.getParentFile().mkdirs();\n" +
            "        writeFile(f, \"# \" + f.getName() + \"\\nprint \\\"OK\\\"\\n\");\n" +
            "        cliOutput.append(\"Đã tạo \" + arg + \"\\n\");\n" +
            "        break;\n" +
            "      }\n" +
            "      case \"mkdir\": {\n" +
            "        new File(wsRoot, arg).mkdirs();\n" +
            "        cliOutput.append(\"Đã tạo thư mục \" + arg + \"\\n\");\n" +
            "        break;\n" +
            "      }\n" +
            "      case \"rm\": {\n" +
            "        File f = new File(wsRoot, arg);\n" +
            "        if (f.exists()) { deleteDir(f); cliOutput.append(\"Đã xóa \" + arg + \"\\n\"); }\n" +
            "        else cliOutput.append(\"Không tồn tại\\n\");\n" +
            "        break;\n" +
            "      }\n" +
            "      case \"plugins\": {\n" +
            "        String[] ps = new File(wsRoot, \"plugins\").list();\n" +
            "        if (ps == null || ps.length == 0) cliOutput.append(\"(Chưa có plugin)\\n\");\n" +
            "        else for (String p : ps) cliOutput.append(\"- \" + p + \"\\n\");\n" +
            "        break;\n" +
            "      }\n" +
            "      case \"install\":\n" +
            "        if (arg.isEmpty()) cliOutput.append(\"Dùng: install <ten_plugin>\\n\");\n" +
            "        else { installPlugin(arg, \"1.0.0\", \"print \\\"Plugin \" + arg + \" installed!\\\"\\n\"); cliOutput.append(\"OK: \" + arg + \"\\n\"); }\n" +
            "        break;\n" +
            "      default:\n" +
            "        cliOutput.append(\"Lệnh không rõ: \" + cmd + \" (gõ 'help')\\n\");\n" +
            "    }\n" +
            "  }\n\n" +
            "  private void writeFile(File f, String text) {\n" +
            "    try {\n" +
            "      if (f.getParentFile() != null) f.getParentFile().mkdirs();\n" +
            "      try (FileOutputStream fos = new FileOutputStream(f)) {\n" +
            "        fos.write(text.getBytes(StandardCharsets.UTF_8));\n" +
            "      }\n" +
            "    } catch (IOException ignored) { }\n" +
            "  }\n\n" +
            "  private String readFile(File f) {\n" +
            "    try (FileInputStream fis = new FileInputStream(f);\n" +
            "         ByteArrayOutputStream bos = new ByteArrayOutputStream()) {\n" +
            "      byte[] buf = new byte[4096];\n" +
            "      int n;\n" +
            "      while ((n = fis.read(buf)) >= 0) bos.write(buf, 0, n);\n" +
            "      return new String(bos.toByteArray(), StandardCharsets.UTF_8);\n" +
            "    } catch (IOException e) { return \"\"; }\n" +
            "  }\n\n" +
            "  private void deleteDir(File f) {\n" +
            "    if (f.isDirectory()) {\n" +
            "      File[] cs = f.listFiles();\n" +
            "      if (cs != null) for (File c : cs) deleteDir(c);\n" +
            "    }\n" +
            "    f.delete();\n" +
            "  }\n\n" +
            "  private String readAsset(String path) throws IOException {\n" +
            "    try (InputStream is = getAssets().open(path);\n" +
            "         ByteArrayOutputStream bos = new ByteArrayOutputStream()) {\n" +
            "      byte[] buf = new byte[4096];\n" +
            "      int n;\n" +
            "      while ((n = is.read(buf)) >= 0) bos.write(buf, 0, n);\n" +
            "      return new String(bos.toByteArray(), StandardCharsets.UTF_8);\n" +
            "    }\n" +
            "  }\n" +
            "}\n";
    }

    private static void addDexToApk(File baseApk, File dexFile, File outApk) throws IOException {
        try (ZipFile zf = new ZipFile(baseApk);
             ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(outApk))) {
            var entries = zf.entries();
            byte[] buf = new byte[8192];
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                if (e.getName().equals("classes.dex")) continue;
                ZipEntry ne = new ZipEntry(e.getName());
                if (e.getMethod() == ZipEntry.STORED || e.getName().equals("resources.arsc")) {
                    byte[] data = readAllBytes(zf.getInputStream(e));
                    ne.setMethod(ZipEntry.STORED);
                    ne.setSize(data.length);
                    ne.setCompressedSize(data.length);
                    java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                    crc.update(data);
                    ne.setCrc(crc.getValue());
                    zos.putNextEntry(ne);
                    zos.write(data);
                    zos.closeEntry();
                } else {
                    zos.putNextEntry(ne);
                    try (InputStream is = zf.getInputStream(e)) {
                        int n;
                        while ((n = is.read(buf)) >= 0) zos.write(buf, 0, n);
                    }
                    zos.closeEntry();
                }
            }
            ZipEntry dexEntry = new ZipEntry("classes.dex");
            zos.putNextEntry(dexEntry);
            try (InputStream is = new FileInputStream(dexFile)) {
                int n;
                while ((n = is.read(buf)) >= 0) zos.write(buf, 0, n);
            }
            zos.closeEntry();
        }
    }

    private static byte[] readAllBytes(InputStream is) throws IOException {
        try (InputStream in = is;
             java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        Files.copy(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    private static void copyDir(File src, File dst) throws IOException {
        if (!dst.exists()) dst.mkdirs();
        File[] children = src.listFiles();
        if (children == null) return;
        for (File c : children) {
            File target = new File(dst, c.getName());
            if (c.isDirectory()) copyDir(c, target);
            else copyFile(c, target);
        }
    }

    private static void collectFiles(File dir, String ext, List<String> out) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File c : children) {
            if (c.isDirectory()) collectFiles(c, ext, out);
            else if (c.getName().endsWith(ext)) out.add(c.getAbsolutePath());
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        f.delete();
    }
}
