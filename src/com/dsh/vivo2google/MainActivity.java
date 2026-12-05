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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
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
 * Layout is one column of cards: header, two import buttons, a settings card (output folder
 * and the naming switch), the run row, then the queue. The bar at the bottom switches
 * between converting, the run log and the about page — the same three things the earlier
 * MotionSwap screen exposed, without the parts this app does not do.
 */
public class MainActivity extends Activity {

    private static final String PERM_IMAGES = "android.permission.READ_MEDIA_IMAGES";
    private static final String PERM_VIDEO = "android.permission.READ_MEDIA_VIDEO";
    private static final String PERM_SELECTED =
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED";

    private static final int REQ_PERMISSIONS = 1;
    private static final int REQ_PICK_IMAGES = 2;
    private static final int REQ_OPEN_DOCUMENT = 3;
    private static final int REQ_DELETE_ORIGINALS = 4;

    private static final int C_BG = 0xFF131315;
    private static final int C_CARD = 0xFF202024;
    private static final int C_CARD_HIGH = 0xFF26262A;
    private static final int C_LINE = 0xFF313136;
    private static final int C_OUTLINE = 0xFF54545C;
    private static final int C_TEXT = 0xFFF2F2F5;
    private static final int C_DIM = 0xFF9A9AA2;
    private static final int C_ACCENT = 0xFF8C7FE0;
    private static final int C_OK = 0xFF7BD88F;
    private static final int C_FAIL = 0xFFFF7B7B;

    private static final String VERSION = "v9 / 1.08";

    private final List<MediaStoreHelper.Photo> queue = new ArrayList<>();

    private ContentResolver resolver;
    private SharedPreferences preferences;
    private String outputDirectory = "vivo2google";
    private boolean keepOriginalName = true;
    private boolean deleteOriginals = false;
    private final List<MediaStoreHelper.Photo> pendingDelete = new ArrayList<>();
    private volatile boolean busy;
    private volatile boolean cancelled;

    private LinearLayout listContainer;
    private TextView emptyView;
    private TextView queueCount;
    private EditText directoryField;
    private TextView supportingLine;
    private LinearLayout progressBox;
    private ProgressBar progressBar;
    private TextView progressText;
    private TextView convertButton;
    private TextView clearButton;
    private Switch namingSwitch;
    private Switch deleteSwitch;
    private Runnable pendingPermissionAction;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        resolver = getContentResolver();
        preferences = getSharedPreferences("vivo2google", MODE_PRIVATE);
        Logger.init(getExternalFilesDir(null));
        outputDirectory = Converter.restoreDirectory(preferences);
        keepOriginalName = preferences.getBoolean("keepOriginal", true);
        deleteOriginals = preferences.getBoolean("deleteOriginal", false);
        setContentView(buildUi());
        render();
        Logger.log("启动 " + VERSION);
        Logger.log("输出目录 Pictures/" + outputDirectory + "/，文件名"
                + (keepOriginalName ? "保留原名" : "加 MVIMG_ 前缀")
                + "，转换后删除原图 " + (deleteOriginals ? "开" : "关"));
    }

    // ------------------------------------------------------------------ UI

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), 0, dp(20), 0);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Header
        TextView title = text("vivo → 谷歌动图", 23, C_TEXT, true);
        title.setLetterSpacing(-0.01f);
        title.setPadding(0, dp(22), 0, 0);
        content.addView(title);
        TextView subtitle = text("单文件 Google Motion Photo · by 酷安", 11, C_DIM, false);
        subtitle.setPadding(0, dp(5), 0, 0);
        content.addView(subtitle);

        // Import
        LinearLayout importRow = new LinearLayout(this);
        importRow.setOrientation(LinearLayout.HORIZONTAL);
        importRow.setPadding(0, dp(16), 0, 0);
        TextView picker = outlinedPill("系统相册选取");
        picker.setOnClickListener(v -> ensurePermissions(this::launchPicker));
        TextView albums = outlinedPill("按相册导入");
        albums.setOnClickListener(v -> ensurePermissions(this::openAlbumChooser));
        importRow.addView(picker, new LinearLayout.LayoutParams(0, dp(44), 1f));
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, dp(44), 1f);
        right.leftMargin = dp(10);
        importRow.addView(albums, right);
        content.addView(importRow);

        TextView hint = text("配对动图（jpg + 同名 mp4）与嵌入式单文件都支持，转换不重新编码",
                11, C_DIM, false);
        hint.setPadding(0, dp(10), 0, 0);
        content.addView(hint);

        content.addView(buildSettingsCard());

        // Run row
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        actionRow.setPadding(0, dp(16), 0, 0);
        convertButton = filledPill("开始转换");
        convertButton.setOnClickListener(v -> startConversion());
        actionRow.addView(convertButton, new LinearLayout.LayoutParams(0, dp(48), 1f));
        clearButton = text("清空", 13, C_DIM, false);
        clearButton.setGravity(Gravity.CENTER);
        clearButton.setOnClickListener(v -> {
            if (busy) return;
            if (queue.isEmpty()) return;
            queue.clear();
            render();
            updateButtons();
        });
        actionRow.addView(clearButton, new LinearLayout.LayoutParams(dp(64), dp(48)));
        content.addView(actionRow);

        progressBox = new LinearLayout(this);
        progressBox.setOrientation(LinearLayout.VERTICAL);
        progressBox.setPadding(0, dp(12), 0, 0);
        progressBox.setVisibility(View.GONE);
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(1000);
        try {
            if (progressBar.getProgressDrawable() != null) {
                progressBar.getProgressDrawable().setTint(C_ACCENT);
            }
            progressBar.setProgressBackgroundTintList(
                    android.content.res.ColorStateList.valueOf(C_LINE));
        } catch (RuntimeException ignored) {
            // a vendor theme may not expose tintable progress drawables
        }
        progressBox.addView(progressBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(4)));
        progressText = text("", 11, C_DIM, false);
        progressText.setPadding(0, dp(7), 0, 0);
        progressBox.addView(progressText);
        content.addView(progressBox);

        // Queue header + list
        LinearLayout queueHeader = new LinearLayout(this);
        queueHeader.setOrientation(LinearLayout.HORIZONTAL);
        queueHeader.setGravity(Gravity.CENTER_VERTICAL);
        queueHeader.setPadding(0, dp(18), 0, dp(8));
        TextView queueTitle = text("队列", 12, C_DIM, false);
        queueHeader.addView(queueTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        queueCount = text("", 11, C_DIM, false);
        queueHeader.addView(queueCount);
        content.addView(queueHeader);

        FrameLayout listArea = new FrameLayout(this);
        content.addView(listArea, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, 0, 0, dp(10));
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        listArea.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = text("还没有选择图片\n点上方按钮导入 vivo 实况照片", 12, C_DIM, false);
        emptyView.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams emptyParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        emptyParams.gravity = Gravity.CENTER;
        listArea.addView(emptyView, emptyParams);

        View barDivider = new View(this);
        barDivider.setBackgroundColor(0xFF2A2A2E);
        root.addView(barDivider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        root.addView(buildBottomBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
        return root;
    }

    private View buildSettingsCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(C_CARD, dp(16), 0, 0));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(16);
        card.setLayoutParams(params);

        card.addView(text("输出目录", 11, C_DIM, false));

        directoryField = new EditText(this);
        directoryField.setSingleLine(true);
        directoryField.setText(outputDirectory);
        directoryField.setTextColor(C_TEXT);
        directoryField.setTextSize(16);
        directoryField.setHint("vivo2google");
        directoryField.setHintTextColor(C_DIM);
        directoryField.setInputType(InputType.TYPE_CLASS_TEXT);
        directoryField.setPadding(0, dp(4), 0, dp(6));
        directoryField.setBackground(null);
        directoryField.addTextChangedListener(new SimpleWatcher(value -> {
            outputDirectory = value.trim();
            Converter.saveDirectory(preferences, outputDirectory);
            renderSupportingLine();
        }));
        card.addView(directoryField, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View divider = new View(this);
        divider.setBackgroundColor(C_LINE);
        card.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        supportingLine = text("保存到 Pictures/" + outputDirectory + "/", 10, C_DIM, false);
        supportingLine.setPadding(0, dp(6), 0, 0);
        card.addView(supportingLine);

        LinearLayout namingRow = new LinearLayout(this);
        namingRow.setOrientation(LinearLayout.HORIZONTAL);
        namingRow.setGravity(Gravity.CENTER_VERTICAL);
        namingRow.setPadding(0, dp(10), 0, 0);
        LinearLayout namingText = new LinearLayout(this);
        namingText.setOrientation(LinearLayout.VERTICAL);
        namingText.addView(text("保留原始文件名", 14, C_TEXT, false));
        TextView namingHint = text("关：MVIMG_IMG_xxx.jpg", 10, C_DIM, false);
        namingHint.setPadding(0, dp(2), 0, 0);
        namingText.addView(namingHint);
        namingRow.addView(namingText, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        namingSwitch = new Switch(this);
        namingSwitch.setChecked(keepOriginalName);
        namingSwitch.setScaleX(0.82f);
        namingSwitch.setScaleY(0.82f);
        namingSwitch.setOnCheckedChangeListener((button, checked) -> {
            keepOriginalName = checked;
            preferences.edit().putBoolean("keepOriginal", checked).apply();
            Logger.log(checked ? "文件名：保留原名" : "文件名：加 MVIMG_ 前缀");
        });
        namingRow.addView(namingSwitch);
        card.addView(namingRow);

        View divider2 = new View(this);
        divider2.setBackgroundColor(C_LINE);
        LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        dividerParams.topMargin = dp(10);
        card.addView(divider2, dividerParams);

        LinearLayout deleteRow = new LinearLayout(this);
        deleteRow.setOrientation(LinearLayout.HORIZONTAL);
        deleteRow.setGravity(Gravity.CENTER_VERTICAL);
        deleteRow.setPadding(0, dp(10), 0, 0);
        LinearLayout deleteText = new LinearLayout(this);
        deleteText.setOrientation(LinearLayout.VERTICAL);
        deleteText.addView(text("转换后删除原图", 14, C_TEXT, false));
        TextView deleteHint = text("连同同名 mp4 一起，删除前系统会再确认", 10, C_DIM, false);
        deleteHint.setPadding(0, dp(2), 0, 0);
        deleteText.addView(deleteHint);
        deleteRow.addView(deleteText, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        deleteSwitch = new Switch(this);
        deleteSwitch.setChecked(deleteOriginals);
        deleteSwitch.setScaleX(0.82f);
        deleteSwitch.setScaleY(0.82f);
        deleteSwitch.setOnCheckedChangeListener((button, checked) -> {
            deleteOriginals = checked;
            preferences.edit().putBoolean("deleteOriginal", checked).apply();
            Logger.log("转换后删除原图 " + (checked ? "打开" : "关闭"));
        });
        deleteRow.addView(deleteSwitch);
        card.addView(deleteRow);
        return card;
    }

    private View buildBottomBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(0xFF0F0F11);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(dp(8), 0, dp(8), 0);

        // Cells are wrap_content and the group is centred, instead of each cell taking a
        // third of the width: on a wide screen the evenly-stretched version reads as three
        // unrelated labels with the middle one floating.
        bar.addView(navItem("转换", true, null), cellParams());
        bar.addView(navItem("日志", false, v -> showLog()), cellParams());
        bar.addView(navItem("说明", false, v -> showAbout()), cellParams());
        return bar;
    }

    private LinearLayout.LayoutParams cellParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        params.leftMargin = dp(12);
        params.rightMargin = dp(12);
        return params;
    }

    private View navItem(String label, boolean active, View.OnClickListener click) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER);
        item.setPadding(dp(14), 0, dp(14), 0);
        View dot = new View(this);
        dot.setBackground(rounded(active ? C_ACCENT : Color.TRANSPARENT, dp(2), 0, 0));
        item.addView(dot, new LinearLayout.LayoutParams(dp(14), dp(3)));
        TextView text = text(label, 11, active ? C_TEXT : C_DIM, active);
        text.setPadding(0, dp(5), 0, 0);
        item.addView(text);
        if (click != null) {
            item.setOnClickListener(click);
            item.setClickable(true);
        }
        return item;
    }

    /** About page: how it works, version, and where the author can be found. */
    private void showAbout() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(20), dp(8), dp(20), dp(8));

        TextView body = text("1. 点「系统相册选取」挑 vivo 实况照片，或「按相册导入」整个相册。\n"
                + "2. 配对动图会显示「配对视频 xxx.mp4」；嵌入式动图会显示「内含视频 N MB」。\n"
                + "3. 结果写入 Pictures/" + outputDirectory + "/，同名自动加 _1、_2，不覆盖。\n"
                + "4. 转换不重新编码：画面与视频保持原始字节。\n\n"
                + "只做 vivo → Google 一个方向。", 12, C_TEXT, false);
        body.setLineSpacing(dp(4), 1f);
        column.addView(body);

        int cardId = getResources().getIdentifier("coolapk_card", "drawable", getPackageName());
        if (cardId != 0) {
            ImageView card = new ImageView(this);
            card.setImageResource(cardId);
            card.setAdjustViewBounds(true);
            card.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(300));
            params.topMargin = dp(14);
            column.addView(card, params);
        }
        TextView credit = text("by 酷安 · 地球相对坐标移动中心", 11, C_DIM, false);
        credit.setGravity(Gravity.CENTER);
        credit.setPadding(0, dp(10), 0, 0);
        column.addView(credit);

        // Quiet footer: the code is here for anyone who wants it, not as a pitch.
        int donateId = getResources().getIdentifier("donate", "drawable", getPackageName());
        if (donateId != 0) {
            View divider = new View(this);
            divider.setBackgroundColor(C_LINE);
            LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
            dividerParams.topMargin = dp(18);
            column.addView(divider, dividerParams);
            ImageView donate = new ImageView(this);
            donate.setImageResource(donateId);
            donate.setAdjustViewBounds(true);
            donate.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(190));
            params.topMargin = dp(12);
            column.addView(donate, params);
            TextView caption = text("微信赞赏码", 9, C_DIM, false);
            caption.setGravity(Gravity.CENTER);
            caption.setPadding(0, dp(4), 0, dp(10));
            column.addView(caption);
        }

        ScrollView scroll = new ScrollView(this);
        scroll.addView(column);
        new AlertDialog.Builder(this)
                .setTitle("说明 · " + VERSION)
                .setView(scroll)
                .setPositiveButton("好", null)
                .show();
    }

    /** Log viewer: selectable, copyable, and the place the build version is shown. */
    private void showLog() {
        String body = Logger.text();
        if (body.isEmpty()) body = "（还没有日志）";
        String path = Logger.filePath();
        String all = (path.isEmpty() ? "" : "日志文件：" + path + "\n\n") + body;

        TextView view = text(all, 10, C_TEXT, false);
        view.setTypeface(Typeface.MONOSPACE);
        view.setTextIsSelectable(true);
        view.setLineSpacing(dp(2), 1f);
        view.setPadding(dp(16), dp(10), dp(16), dp(10));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(view);

        new AlertDialog.Builder(this)
                .setTitle("运行日志 · " + VERSION)
                .setView(scroll)
                .setPositiveButton("复制", (dialog, which) -> {
                    android.content.ClipboardManager clipboard =
                            (android.content.ClipboardManager)
                                    getSystemService(CLIPBOARD_SERVICE);
                    clipboard.setPrimaryClip(ClipData.newPlainText("vivo2google log", all));
                    toast("日志已复制");
                })
                .setNeutralButton("清空", (dialog, which) -> {
                    Logger.clear();
                    toast("日志已清空");
                })
                .setNegativeButton("关闭", null)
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
        if (!video) {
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
                        .setItems(names, (dialog, which) -> importAlbum(buckets.get(which)))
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
        if (requestCode == REQ_DELETE_ORIGINALS) {
            if (resultCode == RESULT_OK) {
                for (MediaStoreHelper.Photo photo : pendingDelete) {
                    photo.status = "已转换 · 原图已删除";
                }
                Logger.log("已删除原图 " + pendingDelete.size() + " 组");
                toast("原图已删除");
            } else {
                Logger.log("用户取消删除原图");
            }
            pendingDelete.clear();
            render();
            updateButtons();
            return;
        }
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
        Logger.log("导入 " + added + " 张");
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
            final List<MediaStoreHelper.Photo> converted = new ArrayList<>();
            for (int index = 0; index < total; index++) {
                if (cancelled) break;
                MediaStoreHelper.Photo photo = work.get(index);
                int position = index + 1;
                runOnUiThread(() -> {
                    photo.status = "转换中…";
                    render();
                    progressText.setText("正在转换 " + position + " / " + total
                            + " · " + photo.name);
                });
                try {
                    Logger.log("转换 " + photo.name);
                    Converter.convert(resolver, photo, outputDirectory, !keepOriginalName);
                    photo.done = true;
                    photo.status = "已转换 → " + photo.outputName;
                    Logger.log("完成 " + photo.name + " → " + photo.outputName);
                    converted.add(photo);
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
            final List<MediaStoreHelper.Photo> convertedCopy = new ArrayList<>(converted);
            runOnUiThread(() -> {
                busy = false;
                progressBox.setVisibility(View.GONE);
                updateButtons();
                new AlertDialog.Builder(this)
                        .setTitle(stopped ? "已停止" : "处理完成")
                        .setMessage("成功 " + succeeded + " / " + total
                                + (failedCount > 0 ? "\n失败 " + failedCount + " 张（见列表状态）" : "")
                                + "\n输出目录：Pictures/" + outputDirectory + "/"
                                + "\n文件名：" + (keepOriginalName ? "保留原名" : "加 MVIMG_ 前缀"))
                        .setPositiveButton("好", (dialog, which) -> {
                            if (deleteOriginals && !stopped && !convertedCopy.isEmpty()) {
                                requestDeleteOriginals(convertedCopy);
                            }
                        })
                        .show();
            });
        }).start();
    }

    /**
     * Asks the system to delete the sources that were just converted.
     *
     * The app never holds write access to the camera roll, so this goes through
     * MediaStore.createDeleteRequest: one system dialog listing everything. Paired photos
     * contribute both halves — deleting only the JPEG would leave an orphan MP4 that the
     * gallery still shows as a live photo with a missing frame.
     */
    private void requestDeleteOriginals(List<MediaStoreHelper.Photo> photos) {
        List<Uri> uris = new ArrayList<>();
        int skipped = 0;
        for (MediaStoreHelper.Photo photo : photos) {
            if (photo.mediaUri != null) {
                uris.add(photo.mediaUri);
            } else {
                skipped++;
            }
            if (photo.videoUri != null) uris.add(photo.videoUri);
        }
        if (uris.isEmpty()) {
            Logger.log("删除原图：无法定位媒体库条目，已跳过 " + skipped + " 张");
            toast("原图不在媒体库中，未删除");
            return;
        }
        try {
            android.app.PendingIntent request =
                    MediaStore.createDeleteRequest(resolver, uris);
            pendingDelete.clear();
            pendingDelete.addAll(photos);
            startIntentSenderForResult(request.getIntentSender(),
                    REQ_DELETE_ORIGINALS, null, 0, 0, 0);
            Logger.log("请求删除原图 " + photos.size() + " 组，共 " + uris.size()
                    + " 个文件" + (skipped > 0 ? "（跳过 " + skipped + " 个无媒体库条目的）" : ""));
        } catch (Exception error) {
            Logger.log("删除原图失败：" + error);
            toast("删除原图失败：" + (error.getMessage() == null ? "系统拒绝" : error.getMessage()));
        }
    }

    // ------------------------------------------------------------------ list

    private void render() {
        if (listContainer == null) return;
        listContainer.removeAllViews();
        emptyView.setVisibility(queue.isEmpty() ? View.VISIBLE : View.GONE);
        if (queueCount != null) {
            queueCount.setText(queue.isEmpty() ? "" : queue.size() + " 张");
        }
        for (MediaStoreHelper.Photo photo : queue) {
            listContainer.addView(card(photo));
        }
    }

    private View card(MediaStoreHelper.Photo photo) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(rounded(C_CARD, dp(14), 0, 0));
        row.setPadding(dp(14), dp(12), dp(8), dp(12));

        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(photo.name, 13, C_TEXT, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        TextView status = text(photo.status, 11, statusColor(photo), false);
        status.setPadding(0, dp(4), 0, 0);
        labels.addView(name);
        labels.addView(status);
        row.addView(labels, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (!busy) {
            TextView remove = text("移除", 12, C_DIM, false);
            remove.setPadding(dp(10), dp(8), dp(8), dp(8));
            remove.setOnClickListener(v -> {
                queue.remove(photo);
                render();
                updateButtons();
            });
            row.addView(remove);
        }

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(8);
        row.setLayoutParams(params);
        return row;
    }

    private int statusColor(MediaStoreHelper.Photo photo) {
        if (photo.error != null) return C_FAIL;
        if (photo.done) return C_OK;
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
        convertButton.setAlpha(busy ? 0.7f : (enabled ? 1f : 0.35f));
        convertButton.setEnabled(enabled);
        convertButton.setText(busy ? "转换中…" : "开始转换");
        if (convertButton.getBackground() instanceof GradientDrawable) {
            GradientDrawable drawable = (GradientDrawable) convertButton.getBackground();
            drawable.setColor(enabled || busy ? C_ACCENT : C_CARD_HIGH);
        }
        clearButton.setAlpha(busy || queue.isEmpty() ? 0.35f : 1f);
        clearButton.setEnabled(!busy && !queue.isEmpty());
    }

    private void renderSupportingLine() {
        if (supportingLine != null) {
            supportingLine.setText("保存到 Pictures/" + outputDirectory + "/");
        }
    }

    // ------------------------------------------------------------------ helpers

    private TextView text(String value, float sizeSp, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    private TextView outlinedPill(String value) {
        TextView view = text(value, 14, C_TEXT, false);
        view.setGravity(Gravity.CENTER);
        view.setClickable(true);
        view.setFocusable(true);
        view.setBackground(rounded(0, dp(22), C_OUTLINE, dp(1)));
        return view;
    }

    private TextView filledPill(String value) {
        TextView view = text(value, 15, Color.WHITE, true);
        view.setGravity(Gravity.CENTER);
        view.setClickable(true);
        view.setFocusable(true);
        view.setBackground(rounded(C_ACCENT, dp(24), 0, 0));
        return view;
    }

    private GradientDrawable rounded(int fillColor, int radius, int strokeColor, int strokeWidth) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setCornerRadius(radius);
        if (fillColor != 0) drawable.setColor(fillColor);
        if (strokeWidth > 0) drawable.setStroke(strokeWidth, strokeColor);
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
