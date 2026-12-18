package com.gathin.tvhome;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.AssetManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.UUID;

/**
 * All-in-One screen: every add-on APK, every theme and repo-files.zip are embedded
 * in this launcher APK under assets/allinone/. Add-ons install as their own packages
 * (Android's rule), themes extract into Config.dir (the folder tools/theme.sh pushes
 * to and Config reads), and repo-files.zip can be extracted and shared.
 */
public final class AllInOneActivity extends Activity {
    private static final String ASSET_ROOT = "allinone";
    private final List<String> labels = new ArrayList<>();
    private final List<Runnable> actions = new ArrayList<>();
    private final Queue<String> installQueue = new ArrayDeque<>();
    private boolean awaitingInstallReturn;
    private TextView status;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        ListView list = new ListView(this);
        list.setBackgroundColor(0xFF101419);
        status = new TextView(this);
        status.setText("সবকিছু এই এক APK-র ভিতরে আছে। রিমোট দিয়ে বেছে OK চাপুন।");
        status.setTextColor(0xFFFFFFFF);
        status.setTextSize(22);
        status.setPadding(48, 32, 48, 24);
        list.addHeaderView(status, null, false);

        List<String> addons = assetNames(ASSET_ROOT + "/addons", ".apk");
        List<String> themes = themeNames();

        addItem("▶ সব অ্যাড-অন একে একে ইনস্টল করুন (" + addons.size() + "টি)", () -> {
            if (!ensureInstallPermission()) return;
            installQueue.clear();
            installQueue.addAll(addons);
            installNext();
        });
        for (String addon : addons) {
            String name = addon.substring(0, addon.length() - 4);
            addItem("অ্যাড-অন ইনস্টল: " + name, () -> {
                if (ensureInstallPermission()) installAddon(addon);
            });
        }
        for (String theme : themes) {
            addItem("থিম চালু করুন: " + theme, () -> applyTheme(theme));
        }
        addItem("সব ফাইল (tools, examples, docs) বের করে শেয়ার করুন", this::shareRepoFiles);
        addItem("ভিতরে কী কী আছে তার তালিকা দেখুন", this::showManifest);

        ArrayAdapter<String> adapter = new ArrayAdapter<String>(
                this, android.R.layout.simple_list_item_1, labels) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView view = (TextView) super.getView(position, convertView, parent);
                view.setTextColor(0xFFFFFFFF);
                view.setTextSize(24);
                view.setPadding(48, 28, 48, 28);
                return view;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            int index = position - list.getHeaderViewsCount();
            if (index >= 0 && index < actions.size()) actions.get(index).run();
        });
        setContentView(list);
        list.requestFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (awaitingInstallReturn) {
            awaitingInstallReturn = false;
            if (!installQueue.isEmpty()) {
                status.setText("পরের অ্যাড-অন ইনস্টল হচ্ছে… বাকি " + installQueue.size() + "টি");
                installNext();
            } else {
                status.setText("সব অ্যাড-অন ইনস্টলের ধাপ শেষ।");
            }
        }
    }

    private void addItem(String label, Runnable action) {
        labels.add(label);
        actions.add(action);
    }

    private List<String> assetNames(String dir, String suffix) {
        try {
            String[] names = getAssets().list(dir);
            List<String> out = new ArrayList<>();
            if (names != null) {
                for (String name : names) if (name.endsWith(suffix)) out.add(name);
            }
            Collections.sort(out);
            return out;
        } catch (IOException e) {
            return Collections.emptyList();
        }
    }

    private List<String> themeNames() {
        List<String> out = new ArrayList<>();
        try {
            String[] names = getAssets().list(ASSET_ROOT + "/themes");
            if (names != null) {
                for (String name : names) {
                    String[] inside = getAssets().list(ASSET_ROOT + "/themes/" + name);
                    if (inside != null && Arrays.asList(inside).contains("config.json")) out.add(name);
                }
            }
        } catch (IOException ignored) {
        }
        Collections.sort(out);
        return out;
    }

    private boolean ensureInstallPermission() {
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            toast("আগে এই অ্যাপকে অন্য অ্যাপ ইনস্টলের অনুমতি দিন, তারপর আবার চাপুন।");
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
            } catch (ActivityNotFoundException e) {
                toast("অনুমতির স্ক্রিন খোলা গেল না। Settings থেকে অনুমতি দিন।");
            }
            return false;
        }
        return true;
    }

    private void installNext() {
        String next = installQueue.poll();
        if (next != null) installAddon(next);
    }

    private void installAddon(String assetName) {
        status.setText("তৈরি হচ্ছে: " + assetName);
        new Thread(() -> {
            try {
                File dir = new File(getCacheDir(), "allinone");
                if (!dir.exists() && !dir.mkdirs()) throw new IOException("cache dir");
                File apk = new File(dir, assetName);
                copyAsset(ASSET_ROOT + "/addons/" + assetName, apk);
                Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".allinone", apk);
                Intent intent = new Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                runOnUiThread(() -> {
                    awaitingInstallReturn = true;
                    try {
                        startActivity(intent);
                    } catch (ActivityNotFoundException e) {
                        awaitingInstallReturn = false;
                        toast("ইনস্টলার খোলা গেল না: " + assetName);
                    }
                });
            } catch (IOException e) {
                runOnUiThread(() -> toast("ফাইল বের করা গেল না: " + assetName));
            }
        }).start();
    }

    private void applyTheme(String theme) {
        status.setText("থিম চালু হচ্ছে: " + theme);
        new Thread(() -> {
            try {
                File dir = Config.dir(this);
                if (dir == null) throw new IOException("theme dir");
                if (!dir.exists() && !dir.mkdirs()) throw new IOException("theme dir");
                String base = ASSET_ROOT + "/themes/" + theme;
                // Clear the previous theme exactly as tools/theme.sh does.
                delete(new File(dir, "wallpaper.jpg"));
                File wallpapers = new File(dir, "wallpapers");
                if (wallpapers.isDirectory()) {
                    File[] old = wallpapers.listFiles();
                    if (old != null) for (File f : old) delete(f);
                }
                extractAssetTree(base, dir);
                writeText(new File(dir, "theme_revision"), UUID.randomUUID().toString().replace("-", ""));
                // Bump the settings revision so Home rebuilds with the new theme on resume.
                getSharedPreferences(Config.SETTINGS_NAME, MODE_PRIVATE).edit()
                        .putLong(Config.SETTINGS_REVISION_KEY, System.currentTimeMillis()).commit();
                runOnUiThread(() -> {
                    toast("থিম চালু হলো: " + theme);
                    Intent home = new Intent(this, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    startActivity(home);
                    finish();
                });
            } catch (IOException e) {
                runOnUiThread(() -> toast("থিম চালু করা গেল না: " + theme));
            }
        }).start();
    }

    private void extractAssetTree(String assetPath, File targetDir) throws IOException {
        AssetManager assets = getAssets();
        String[] children = assets.list(assetPath);
        if (children == null || children.length == 0) {
            copyAsset(assetPath, targetDir);
            return;
        }
        if (!targetDir.exists() && !targetDir.mkdirs()) throw new IOException("mkdir " + targetDir);
        for (String child : children) {
            extractAssetTree(assetPath + "/" + child, new File(targetDir, child));
        }
    }

    private void shareRepoFiles() {
        new Thread(() -> {
            try {
                File dir = new File(getCacheDir(), "allinone");
                if (!dir.exists() && !dir.mkdirs()) throw new IOException("cache dir");
                File zip = new File(dir, "repo-files.zip");
                copyAsset(ASSET_ROOT + "/repo-files.zip", zip);
                Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".allinone", zip);
                Intent intent = new Intent(Intent.ACTION_SEND)
                        .setType("application/zip")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                runOnUiThread(() -> {
                    try {
                        startActivity(Intent.createChooser(intent, "repo-files.zip"));
                    } catch (ActivityNotFoundException e) {
                        toast("শেয়ার করার অ্যাপ পাওয়া গেল না। ফাইল আছে: " + zip.getAbsolutePath());
                    }
                });
            } catch (IOException e) {
                runOnUiThread(() -> toast("ফাইল বের করা গেল না।"));
            }
        }).start();
    }

    private void showManifest() {
        new Thread(() -> {
            String text;
            try (InputStream in = getAssets().open(ASSET_ROOT + "/MANIFEST.txt")) {
                byte[] bytes = new byte[in.available()];
                int read = in.read(bytes);
                text = new String(bytes, 0, Math.max(read, 0), "UTF-8");
            } catch (IOException e) {
                text = "তালিকা পাওয়া গেল না।";
            }
            String shown = text.length() > 4000 ? text.substring(0, 4000) : text;
            runOnUiThread(() -> new android.app.AlertDialog.Builder(this)
                    .setTitle("ভিতরে যা যা আছে")
                    .setMessage(shown)
                    .setPositiveButton("ঠিক আছে", null)
                    .show());
        }).start();
    }

    private void copyAsset(String assetPath, File target) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) throw new IOException("mkdir");
        try (InputStream in = getAssets().open(assetPath);
             OutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        }
    }

    private void writeText(File target, String text) throws IOException {
        try (OutputStream out = new FileOutputStream(target)) {
            out.write(text.getBytes("US-ASCII"));
        }
    }

    private void delete(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) delete(child);
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        status.setText(message);
    }
}
