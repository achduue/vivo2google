package com.dsh.vivo2google;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Switch;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Single screen: pick vivo live photos, convert them to Google Motion Photos.
 *
 * The look follows the MotionSwap UI this app was modelled on — dark surface, outlined pill
 * buttons, an outlined output-directory field, a card list of queued files. The feature set
 * is deliberately one direction only (vivo → Google); Xiaomi, Huawei and extraction are out
 * of scope, which is what makes the whole pipeline small enough to audit.
 */
public class MainActivity extends Activity {

    private static final String PERM_IMAGES = "android.permission.READ_MEDIA_IMAGES";
    private static final String PERM_VIDEO = "android.permission.READ_MEDIA_VIDEO";
    private static final String PERM_SELECTED =
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED";

    private static final int REQ_PERMISSIONS = 1;
    private static final int REQ_PICK_IMAGES = 2;
    private static final int REQ_OPEN_DOCUMENT = 3;

    private static final int C_BG = 0xFF1C1C1E;
    private static final int C_SURFACE = 0xFF2C2C2E;
    private static final int C_OUTLINE = 0xFF6E6E73;
    private static final int C_TEXT = 0xFFFFFFFF;
    private static final int C_DIM = 0xFFA1A1A6;
    private static final int C_ACCENT = 0xFF8C7FE0;
    private static final String VERSION = "v6 / 1.05";

    private final List<MediaStoreHelper.Photo> queue = new ArrayList<>();

    private ContentResolver resolver;
    private SharedPreferences preferences;
    private String outputDirectory = "vivo2google";
    private boolean keepOriginalName = true;
    private volatile boolean busy;
    private volatile boolean cancelled;

    private LinearLayout listContainer;
    private TextView emptyView;
    private EditText directoryField;
    private LinearLayout progressBox;
    private ProgressBar progressBar;
    private TextView progressText;
    private TextView convertButton;
    private TextView clearButton;
    private Runnable pendingPermissionAction;
    private Switch prefixSwitch;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        resolver = getContentResolver();
        preferences = getSharedPreferences("vivo2google", MODE_PRIVATE);
        Logger.init(getExternalFilesDir(null));
        outputDirectory = Converter.restoreDirectory(preferences);
        keepOriginalName = preferences.getBoolean("keepOriginal", true);
        setContentView(buildUi());
        render();
        Logger.log("启动 " + VERSION);
        Logger.log("输出目录 Pictures/" + outputDirectory + "/，文件名"
                + (keepOriginalName ? "保留原名" : "加 MVIMG_ 前缀"));
        detectAll();
    }

    // ------------------------------------------------------------------ UI construction

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), 0, dp(20), 0);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView title = text("vivo → 谷歌动图", 25, C_TEXT, true);
        title.setPadding(0, dp(30), 0, 0);
        content.addView(title);

        // Two outlined import buttons, as on the reference screen.
        LinearLayout importRow = new LinearLayout(this);
        importRow.setOrientation(LinearLayout.HORIZONTAL);
        importRow.setPadding(0, dp(20), 0, 0);
        TextView picker = pill("系统相册选取", false);
        picker.setOnClickListener(v -> ensurePermissions(this::launchPicker));
        TextView albums = pill("按相册导入", false);
        albums.setOnClickListener(v -> ensurePermissions(this::openAlbumChooser));
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(46), 1f);
        importRow.addView(picker, half);
        LinearLayout.LayoutParams halfSpaced = new LinearLayout.LayoutParams(0, dp(46), 1f);
        halfSpaced.leftMargin = dp(10);
        importRow.addView(albums, halfSpaced);
        content.addView(importRow);

        TextView hint = text("vivo 配对动图（jpg + 同名 mp4）与嵌入式单文件都能转换；输出为单文件 Google 动图", 12, C_DIM, false);
        hint.setLineSpacing(dp(3), 1f);
        hint.setPadding(0, dp(12), 0, 0);
        content.addView(hint);

        TextView formatLabel = text("输出格式", 13, C_DIM, false);
        formatLabel.setPadding(0, dp(18), 0, dp(6));
        content.addView(formatLabel);
        TextView formatValue = text("Google / Pixel 动图 · 单文件，相册与 Google 相册可播放", 14, C_TEXT, false);
        content.addView(formatValue);

        TextView outputLabel = text("输出目录", 13, C_DIM, false);
        outputLabel.setPadding(0, dp(18), 0, dp(6));
        content.addView(outputLabel);

        directoryField = new EditText(this);
        directoryField.setSingleLine(true);
        directoryField.setText(outputDirectory);
        directoryField.setTextColor(C_TEXT);
        directoryField.setTextSize(15);
        directoryField.setHint("vivo2google");
        directoryField.setHintTextColor(C_DIM);
        directoryField.setInputType(InputType.TYPE_CLASS_TEXT);
        directoryField.setPadding(dp(14), dp(12), dp(14), dp(12));
        directoryField.setBackground(outlined(dp(10)));
        directoryField.addTextChangedListener(new SimpleWatcher(text -> {
            outputDirectory = text.trim();
            Converter.saveDirectory(preferences, outputDirectory);
        }));
        content.addView(directoryField, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        supportingLine = text("保存到 Pictures/" + outputDirectory + "/", 12, C_DIM, false);
        supportingLine.setPadding(dp(2), dp(6), 0, 0);
        content.addView(supportingLine);

        // One choice, framed the way it is actually asked for: keep the camera's name, or
        // stamp the MVIMG_ prefix. Off is the only case that renames anything.
        LinearLayout prefixRow = new LinearLayout(this);
        prefixRow.setOrientation(LinearLayout.HORIZONTAL);
        prefixRow.setGravity(Gravity.CENTER_VERTICAL);
        prefixRow.setPadding(0, dp(14), 0, 0);
        TextView prefixLabel = text("保留原始文件名", 14, C_TEXT, false);
        prefixRow.addView(prefixLabel, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        prefixSwitch = new Switch(this);
        prefixSwitch.setChecked(keepOriginalName);
        prefixSwitch.setOnCheckedChangeListener((button, checked) -> {
            keepOriginalName = checked;
            preferences.edit().putBoolean("keepOriginal", checked).apply();
            Logger.log(checked ? "文件名：保留原名" : "文件名：加 MVIMG_ 前缀");
        });
        prefixRow.addView(prefixSwitch);
        content.addView(prefixRow);
        TextView namingHint = text("开：IMG_xxx.jpg　　关：MVIMG_IMG_xxx.jpg", 11, C_DIM, false);
        namingHint.setPadding(dp(2), dp(4), 0, 0);
        content.addView(namingHint);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setPadding(0, dp(18), 0, 0);
        convertButton = pill("开始转换", true);
        convertButton.setOnClickListener(v -> startConversion());
        actionRow.addView(convertButton, new LinearLayout.LayoutParams(0, dp(48), 1f));
        clearButton = text("清空", 15, C_TEXT, false);
        clearButton.setGravity(Gravity.CENTER);
        clearButton.setPadding(dp(16), 0, dp(8), 0);
        clearButton.setOnClickListener(v -> {
            if (busy) return;
            queue.clear();
            render();
            updateButtons();
        });
        actionRow.addView(clearButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
        content.addView(actionRow);

        progressBox = new LinearLayout(this);
        progressBox.setOrientation(LinearLayout.VERTICAL);
        progressBox.setPadding(0, dp(16), 0, 0);
        progressBox.setVisibility(View.GONE);
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(1000);
        progressBox.addView(progressBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6)));
        progressText = text("", 12, C_DIM, false);
        progressText.setPadding(0, dp(8), 0, 0);
        progressBox.addView(progressText);
        content.addView(progressBox);

        FrameLayout listArea = new FrameLayout(this);
        content.addView(listArea, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, dp(14), 0, dp(14));
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        listArea.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = text("还没有选择图片", 14, C_DIM, false);
        FrameLayout.LayoutParams emptyParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        emptyParams.gravity = Gravity.CENTER;
        listArea.addView(emptyView, emptyParams);

        root.addView(buildBottomBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(62)));
        return root;
    }

    /** A bottom bar with the one active section, mirroring the reference screen's nav. */
    private View buildBottomBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(0xFF232326);
        bar.setGravity(Gravity.CENTER);

        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER);
        View mark = new View(this);
        mark.setBackground(rounded(C_TEXT, dp(3), 0, 0));
        item.addView(mark, new LinearLayout.LayoutParams(dp(22), dp(3)));
        TextView label = text("转换", 12, C_TEXT, true);
        label.setPadding(0, dp(6), 0, 0);
        item.addView(label);
        bar.addView(item, new LinearLayout.LayoutParams(dp(120), dp(52)));

        TextView logButton = text("日志", 12, C_DIM, false);
        logButton.setGravity(Gravity.CENTER);
        logButton.setPadding(dp(24), 0, dp(24), 0);
        logButton.setOnClickListener(v -> showLog());
        bar.addView(logButton, new LinearLayout.LayoutParams(dp(110), dp(52)));

        TextView help = text("说明", 12, C_DIM, false);
        help.setGravity(Gravity.CENTER);
        help.setPadding(dp(24), 0, dp(24), 0);
        help.setOnClickListener(v -> showHelp());
        bar.addView(help, new LinearLayout.LayoutParams(dp(120), dp(52)));
        return bar;
    }

    /** Log viewer: selectable, copyable, and the place the build version is shown. */
    private void showLog() {
        String body = Logger.text();
        if (body.isEmpty()) body = "（还没有日志）";
        String path = Logger.filePath();
        String text = (path.isEmpty() ? "" : "日志文件：" + path + "\n\n") + body;
        android.widget.TextView view = text(text, 11, C_TEXT, false);
        view.setTypeface(Typeface.MONOSPACE);
        view.setTextIsSelectable(true);
        view.setLineSpacing(dp(2), 1f);
        view.setPadding(dp(16), dp(12), dp(16), dp(12));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(view);

        new AlertDialog.Builder(this)
                .setTitle("运行日志 · " + VERSION)
                .setView(scroll)
                .setPositiveButton("复制", (dialog, which) -> {
                    android.content.ClipboardManager clipboard =
                            (android.content.ClipboardManager)
                                    getSystemService(CLIPBOARD_SERVICE);
                    String dump = (Logger.filePath().isEmpty() ? ""
                            : "日志文件：" + Logger.filePath() + "\n\n") + Logger.text();
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText(
                            "vivo2google log", dump));
                    toast("日志已复制");
                })
                .setNeutralButton("清空", (dialog, which) -> {
                    Logger.clear();
                    toast("日志已清空");
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showHelp() {
        new AlertDialog.Builder(this)
                .setTitle("怎么用")
                .setMessage("1. 点「系统相册选取」挑 vivo 实况照片，或「按相册导入」整个相册。\n"
                        + "2. 配对动图会显示「配对视频 xxx.mp4」；嵌入式动图会显示「内含视频 N MB」。\n"
                        + "3. 「保留原始文件名」默认开，关掉后输出会加 MVIMG_ 前缀；"
                        + "点底部「日志」可查看每次检测/转换的详细原因并复制。\n"
                        + "4. 点「开始转换」，结果写入 Pictures/"
                        + outputDirectory + "/。\n\n"
                        + "说明：转换不重新编码，画面与视频保持原始字节；已经转过的照片会追加 _1 等后缀，不会覆盖。")
                .setPositiveButton("好", null)
                .show();
    }

    // ------------------------------------------------------------------ import

    private void ensurePermissions(Runnable action) {
        List<String> needed = new ArrayList<>();
        if (checkSelfPermission(PERM_IMAGES) != PackageManager.PERMISSION_GRANTED) {
            needed.add(PERM_IMAGES);
        }
        if (checkSelfPermission(PERM_VIDEO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(PERM_VIDEO);
        }
        if (Build.VERSION.SDK_INT >= 34
                && checkSelfPermission(PERM_SELECTED) != PackageManager.PERMISSION_GRANTED) {
            needed.add(PERM_SELECTED);
        }
        if (needed.isEmpty()) {
            action.run();
            return;
        }
        pendingPermissionAction = action;
        requestPermissions(needed.toArray(new String[0]), REQ_PERMISSIONS);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMISSIONS) return;
        Runnable action = pendingPermissionAction;
        pendingPermissionAction = null;
        boolean images = checkSelfPermission(PERM_IMAGES) == PackageManager.PERMISSION_GRANTED;
        boolean video = checkSelfPermission(PERM_VIDEO) == PackageManager.PERMISSION_GRANTED;
        Logger.log("权限：照片=" + (images ? "全部" : "部分/无") + "，视频=" + (video ? "有" : "无"));
        if (!images && checkSelfPermission(PERM_SELECTED) != PackageManager.PERMISSION_GRANTED) {
            toast("需要照片访问权限才能读取所选照片；若只选了「部分照片」，请到系统设置里改为允许全部");
            return;
        }
        if (checkSelfPermission(PERM_VIDEO) != PackageManager.PERMISSION_GRANTED) {
            toast("未授予视频权限：配对动图的 mp4 可能找不到，嵌入式动图不受影响");
        }
        if (action != null) action.run();
    }

    private void launchPicker() {
        Intent intent;
        if (Build.VERSION.SDK_INT >= 33) {
            intent = new Intent(MediaStore.ACTION_PICK_IMAGES);
            intent.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 100);
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            intent.setType("image/*");
        } else {
            intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            intent.setType("image/*");
        }
        try {
            startActivityForResult(intent, REQ_PICK_IMAGES);
        } catch (RuntimeException error) {
            // A device without the photo picker still has the document picker.
            Intent fallback = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            fallback.addCategory(Intent.CATEGORY_OPENABLE);
            fallback.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            fallback.setType("image/*");
            startActivityForResult(fallback, REQ_OPEN_DOCUMENT);
        }
    }

    private void openAlbumChooser() {
        toast("正在读取相册…");
        new Thread(() -> {
            List<MediaStoreHelper.Bucket> buckets = MediaStoreHelper.loadAlbums(resolver);
            runOnUiThread(() -> {
                if (buckets.isEmpty()) {
                    toast("没有读到相册；请确认已允许访问所有照片和视频");
                    return;
                }
                String[] names = new String[buckets.size()];
                for (int i = 0; i < buckets.size(); i++) {
                    names[i] = buckets.get(i).name + " · " + buckets.get(i).count + " 张";
                }
                new AlertDialog.Builder(this)
                        .setTitle("选择相册")
                        .setItems(names, (dialog, which) ->
                                importAlbum(buckets.get(which)))
                        .setNegativeButton("取消", null)
                        .show();
            });
        }).start();
    }

    private void importAlbum(MediaStoreHelper.Bucket bucket) {
        toast("正在读取 " + bucket.name + " …");
        new Thread(() -> {
            List<MediaStoreHelper.Photo> photos = MediaStoreHelper.loadAlbum(resolver, bucket);
            runOnUiThread(() -> addPhotos(photos, "该相册里没有图片"));
        }).start();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode != REQ_PICK_IMAGES && requestCode != REQ_OPEN_DOCUMENT) return;

        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                uris.add(clip.getItemAt(i).getUri());
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;
        if (requestCode == REQ_OPEN_DOCUMENT) {
            for (Uri uri : uris) {
                try {
                    getContentResolver().takePersistableUriPermission(
                            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (SecurityException ignored) {
                }
            }
        }
        toast("正在读取所选图片…");
        new Thread(() -> {
            List<MediaStoreHelper.Photo> photos = MediaStoreHelper.loadPicked(resolver, uris);
            runOnUiThread(() -> addPhotos(photos, "未能读取所选图片"));
        }).start();
    }

    private void addPhotos(List<MediaStoreHelper.Photo> photos, String emptyMessage) {
        if (photos.isEmpty()) {
            toast(emptyMessage);
            return;
        }
        Set<String> existing = new HashSet<>();
        for (MediaStoreHelper.Photo photo : queue) existing.add(photo.uri.toString());
        int added = 0;
        for (MediaStoreHelper.Photo photo : photos) {
            if (!photo.isJpeg()) continue;
            if (!existing.add(photo.uri.toString())) continue;
            queue.add(photo);
            added++;
        }
        if (added == 0) {
            toast("所选图片都已在列表里（或不是 JPEG）");
            return;
        }
        toast("已加入 " + added + " 张，正在查找视频…");
        render();
        updateButtons();
        detectAll();
    }

    // ------------------------------------------------------------------ detection

    private void detectAll() {
        List<MediaStoreHelper.Photo> pending = new ArrayList<>();
        for (MediaStoreHelper.Photo photo : queue) {
            if (!photo.ready && !photo.done && photo.status.startsWith("待检测")) {
                pending.add(photo);
            }
        }
        if (pending.isEmpty()) return;
        new Thread(() -> {
            for (MediaStoreHelper.Photo photo : pending) {
                MediaStoreHelper.detect(resolver, photo);
                runOnUiThread(() -> {
                    render();
                    updateButtons();
                });
            }
        }).start();
    }

    // ------------------------------------------------------------------ conversion

    private void startConversion() {
        if (busy) return;
        List<MediaStoreHelper.Photo> work = new ArrayList<>();
        for (MediaStoreHelper.Photo photo : queue) {
            if (photo.ready && !photo.done && photo.error == null) work.add(photo);
        }
        if (work.isEmpty()) {
            toast("没有可转换的图片：需要配对视频或内含视频");
            return;
        }
        if (outputDirectory.trim().isEmpty()) outputDirectory = "vivo2google";
        busy = true;
        cancelled = false;
        progressBox.setVisibility(View.VISIBLE);
        progressBar.setProgress(0);
        updateButtons();
        final int total = work.size();
        new Thread(() -> {
            int ok = 0;
            int failed = 0;
            for (int index = 0; index < total; index++) {
                if (cancelled) break;
                MediaStoreHelper.Photo photo = work.get(index);
                int position = index + 1;
                runOnUiThread(() -> {
                    photo.status = "转换中…";
                    render();
                    progressText.setText("正在转换 " + position + " / " + total + " · " + photo.name);
                });
                try {
                    Logger.log("转换 " + photo.name);
                    Converter.convert(resolver, photo, outputDirectory, !keepOriginalName);
                    photo.done = true;
                    photo.status = "已转换 → " + photo.outputName;
                    Logger.log("完成 " + photo.name + " → " + photo.outputName);
                    ok++;
                } catch (IOException | RuntimeException error) {
                    photo.error = error.getMessage() == null ? "转换失败" : error.getMessage();
                    photo.status = "失败：" + photo.error;
                    Logger.log("失败 " + photo.name + "：" + photo.error);
                    failed++;
                }
                final int done = ok + failed;
                runOnUiThread(() -> {
                    progressBar.setProgress((int) (1000L * done / total));
                    render();
                });
            }
            final int succeeded = ok;
            final int failedCount = failed;
            final boolean stopped = cancelled;
            runOnUiThread(() -> {
                busy = false;
                progressBox.setVisibility(View.GONE);
                updateButtons();
                String title = stopped ? "已停止" : "处理完成";
                new AlertDialog.Builder(this)
                        .setTitle(title)
                        .setMessage("成功 " + succeeded + " / " + total
                                + (failedCount > 0 ? "\n失败 " + failedCount + " 张（见列表状态）" : "")
                                + "\n输出目录：Pictures/" + outputDirectory + "/"
                                + "\n文件名：" + (keepOriginalName ? "保留原名" : "加 MVIMG_ 前缀"))
                        .setPositiveButton("好", null)
                        .show();
            });
        }).start();
    }

    // ------------------------------------------------------------------ list rendering

    private void render() {
        if (listContainer == null) return;
        listContainer.removeAllViews();
        emptyView.setVisibility(queue.isEmpty() ? View.VISIBLE : View.GONE);
        for (MediaStoreHelper.Photo photo : queue) {
            listContainer.addView(card(photo));
        }
    }

    private View card(MediaStoreHelper.Photo photo) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(rounded(C_SURFACE, dp(14), 0, 0));
        row.setPadding(dp(16), dp(14), dp(10), dp(14));

        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(photo.name, 14, C_TEXT, true);
        TextView status = text(photo.status, 12, statusColor(photo), false);
        status.setPadding(0, dp(4), 0, 0);
        labels.addView(name);
        labels.addView(status);
        row.addView(labels, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (!busy) {
            TextView remove = text("移除", 13, C_DIM, false);
            remove.setPadding(dp(10), dp(6), dp(6), dp(6));
            remove.setOnClickListener(v -> {
                queue.remove(photo);
                render();
                updateButtons();
            });
            row.addView(remove);
        }

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(10);
        row.setLayoutParams(params);
        return row;
    }

    private int statusColor(MediaStoreHelper.Photo photo) {
        if (photo.error != null) return 0xFFFF6B6B;
        if (photo.done) return 0xFF7BD88F;
        if (photo.ready) return C_ACCENT;
        return C_DIM;
    }

    private void updateButtons() {
        boolean convertible = false;
        for (MediaStoreHelper.Photo photo : queue) {
            if (photo.ready && !photo.done) {
                convertible = true;
                break;
            }
        }
        boolean enabled = convertible && !busy;
        convertButton.setAlpha(enabled ? 1f : 0.45f);
        convertButton.setEnabled(enabled);
        convertButton.setText(busy ? "转换中…" : "开始转换");
        clearButton.setAlpha(busy ? 0.4f : 1f);
        clearButton.setEnabled(!busy);
        // The supporting line follows the field, so it has to be rebuilt on edit.
        renderSupportingLine();
    }

    private TextView supportingLine;

    private void renderSupportingLine() {
        if (supportingLine != null && directoryField != null) {
            supportingLine.setText("保存到 Pictures/" + outputDirectory + "/");
        }
    }

    // ------------------------------------------------------------------ small helpers

    private TextView text(String value, float sizeSp, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    private TextView pill(String value, boolean filled) {
        TextView view = text(value, 15, C_TEXT, false);
        view.setGravity(Gravity.CENTER);
        view.setClickable(true);
        view.setFocusable(true);
        if (filled) {
            view.setBackground(rounded(filledColor(), dp(24), 0, 0));
        } else {
            view.setBackground(rounded(0, dp(24), C_OUTLINE, dp(1)));
        }
        return view;
    }

    private int filledColor() {
        return 0xFF3A3A3C;
    }

    private GradientDrawable rounded(int fillColor, int radius, int strokeColor, int strokeWidth) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setCornerRadius(radius);
        if (fillColor != 0) drawable.setColor(fillColor);
        if (strokeWidth > 0) drawable.setStroke(strokeWidth, strokeColor);
        return drawable;
    }

    private GradientDrawable outlined(int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setCornerRadius(radius);
        drawable.setColor(Color.TRANSPARENT);
        drawable.setStroke(dp(1), 0xFF5A5A5F);
        return drawable;
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    /** Minimal TextWatcher: one callback, no boilerplate. */
    private static final class SimpleWatcher implements android.text.TextWatcher {
        interface OnText {
            void onText(String text);
        }

        private final OnText callback;

        SimpleWatcher(OnText callback) {
            this.callback = callback;
        }

        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {
        }

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {
            callback.onText(s == null ? "" : s.toString());
        }

        @Override
        public void afterTextChanged(android.text.Editable s) {
        }
    }
}
