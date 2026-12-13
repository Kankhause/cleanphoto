package io.github.ccch1mneyyy.cleanphoto;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.ProgressDialog;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.MediaScannerConnection;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 唯一界面：启动页 + 处理相册「分享」进来的照片。
 * 去元数据后通过 MediaStore 写回原图所在相册目录，系统相册直接可见。
 */
public class MainActivity extends Activity {

    private static final int REQ_PICK = 1001;
    private static final int REQ_PERMISSION = 1002;
    private static final int REQ_WRITE = 1003;
    private static final int MAX_BYTES = 128 * 1024 * 1024;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    private TextView hintView;
    private TextView statusView;
    private Button pickButton;
    private Button recentButton;
    private ProgressDialog progress;
    private volatile boolean busy;
    private List<Uri> pendingUris;
    private boolean pendingClose;
    private boolean pendingOverwrite;
    private boolean pendingRecent;
    private List<OverwriteJob> pendingJobs;
    private boolean pendingWriteClose;
    private CheckBox overwriteBox;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        worker.execute(new Runnable() {
            @Override
            public void run() {
                final int[] result = OverwriteBackup.restorePending(MainActivity.this);
                if (result[0] + result[1] + result[2] > 0) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            StringBuilder message = new StringBuilder();
                            if (result[0] > 0) {
                                message.append("已恢复上次没写完的 ").append(result[0]).append(" 张原图");
                            }
                            if (result[1] > 0) {
                                if (message.length() > 0) {
                                    message.append("；");
                                }
                                message.append(result[1]).append(" 张原图已另存到 下载/DSH-Go");
                            }
                            if (result[2] > 0) {
                                if (message.length() > 0) {
                                    message.append("；");
                                }
                                message.append(result[2]).append(" 张备份暂时没恢复（已保留）");
                            }
                            toast(message.toString());
                        }
                    });
                }
            }
        });
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onDestroy() {
        // 正在写原图时不要中断：宁可让它写完，也不能留下半张图
        if (!busy) {
            worker.shutdown();
        }
        dismissProgress();
        super.onDestroy();
    }

    // ── 界面 ──────────────────────────────────────────────────────────────

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.WHITE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("去元数据");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.rgb(0x1A, 0x1A, 0x1A));
        root.addView(title);

        TextView desc = new TextView(this);
        desc.setText("把照片里的位置、拍摄时间、手机型号、厂商参数等元数据去掉。\n\n"
                + "· 默认生成干净副本，写进原图所在的相册，原图不动\n"
                + "· 勾选下面的开关则直接覆盖原图本身\n"
                + "· JPG / PNG / WebP 无损去元数据（不重编码）\n"
                + "· HEIC 会转成 JPG（有损，副本模式）\n"
                + "· 也可以直接从相册「分享」照片过来");
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        desc.setTextColor(Color.rgb(0x44, 0x44, 0x44));
        desc.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.topMargin = dp(12);
        root.addView(desc, descLp);

        overwriteBox = new CheckBox(this);
        overwriteBox.setText("直接覆盖原图（不生成副本，不可恢复）");
        overwriteBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        overwriteBox.setTextColor(Color.rgb(0x99, 0x33, 0x00));
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        boxLp.topMargin = dp(14);
        root.addView(overwriteBox, boxLp);

        pickButton = new Button(this);
        pickButton.setText("选择照片");
        pickButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        pickButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickPhotos();
            }
        });
        LinearLayout.LayoutParams buttonLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        buttonLp.topMargin = dp(20);
        root.addView(pickButton, buttonLp);

        recentButton = new Button(this);
        recentButton.setText("处理最近一张照片");
        recentButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        recentButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                processRecent();
            }
        });
        LinearLayout.LayoutParams recentLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        recentLp.topMargin = dp(10);
        root.addView(recentButton, recentLp);

        Button galleryButton = new Button(this);
        galleryButton.setText("打开相册看看");
        galleryButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        galleryButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openGallery();
            }
        });
        LinearLayout.LayoutParams galleryLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        galleryLp.topMargin = dp(10);
        root.addView(galleryButton, galleryLp);

        statusView = new TextView(this);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        statusView.setTextColor(Color.rgb(0x33, 0x55, 0x33));
        statusView.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.topMargin = dp(20);
        root.addView(statusView, statusLp);

        hintView = new TextView(this);
        hintView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hintView.setTextColor(Color.rgb(0x88, 0x88, 0x88));
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintLp.topMargin = dp(24);
        root.addView(hintView, hintLp);

        return scroll;
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics());
    }

    // ── 入口 ──────────────────────────────────────────────────────────────

    private void handleIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri uri = getStream(intent);
            if (uri == null) {
                status("分享进来的照片读不到");
                return;
            }
            List<Uri> uris = new ArrayList<>();
            uris.add(uri);
            process(uris, true);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> uriList = getStreams(intent);
            if (uriList == null || uriList.isEmpty()) {
                status("分享进来的照片读不到");
                return;
            }
            process(uriList, true);
        }
    }

    @SuppressWarnings("deprecation")
    private Uri getStream(Intent intent) {
        Object value = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        return value instanceof Uri ? (Uri) value : null;
    }

    @SuppressWarnings("deprecation")
    private ArrayList<Uri> getStreams(Intent intent) {
        ArrayList<Uri> result = new ArrayList<>();
        Object value = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
        if (value instanceof ArrayList) {
            for (Object item : (ArrayList<?>) value) {
                if (item instanceof Uri) {
                    result.add((Uri) item);
                }
            }
        }
        return result;
    }

    private void pickPhotos() {
        if (busy) {
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(intent, REQ_PICK);
        } catch (Exception e) {
            status("没有可用的文件选择器：" + e.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_WRITE) {
            List<OverwriteJob> jobs = pendingJobs;
            boolean close = pendingWriteClose;
            pendingJobs = null;
            pendingWriteClose = false;
            if (resultCode == RESULT_OK && jobs != null && !jobs.isEmpty()) {
                runOverwriteJobs(jobs, close);
            } else {
                status("没有获得修改许可，已取消（原图未改动）");
            }
            return;
        }
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) {
            return;
        }
        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null) {
                    uris.add(uri);
                }
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) {
            status("没有选中照片");
            return;
        }
        process(uris, false);
    }

    // ── 「处理最近一张」 ──────────────────────────────────────────────────

    private void processRecent() {
        if (busy) {
            return;
        }
        if (!hasMediaPermission()) {
            pendingRecent = true;
            requestMediaPermission();
            return;
        }
        queryRecentAndProcess();
    }

    private String[] mediaPermissions() {
        if (Build.VERSION.SDK_INT >= 34) {
            // Android 14 允许「仅选中的照片」，两个都申请；用户选部分也给用
            return new String[] {
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            };
        }
        if (Build.VERSION.SDK_INT >= 33) {
            return new String[] { Manifest.permission.READ_MEDIA_IMAGES };
        }
        return new String[] { Manifest.permission.READ_EXTERNAL_STORAGE };
    }

    private boolean hasMediaPermission() {
        for (String permission : mediaPermissions()) {
            if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
                return true;
            }
        }
        return false;
    }

    private void requestMediaPermission() {
        requestPermissions(mediaPermissions(), REQ_PERMISSION);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMISSION) {
            return;
        }
        boolean granted = false;
        for (int result : grantResults) {
            if (result == PackageManager.PERMISSION_GRANTED) {
                granted = true;
                break;
            }
        }
        if (pendingRecent) {
            pendingRecent = false;
            if (granted) {
                queryRecentAndProcess();
            } else {
                status("需要相册读取权限才能取最近一张；也可以用「选择照片」");
            }
            return;
        }
        // 没给权限也继续处理，只是可能认不出原相册，会落到相机相册
        List<Uri> uris = pendingUris;
        boolean close = pendingClose;
        boolean overwrite = pendingOverwrite;
        pendingUris = null;
        pendingClose = false;
        pendingOverwrite = false;
        if (uris != null && !uris.isEmpty()) {
            startProcessing(uris, close, overwrite);
        }
    }

    private void queryRecentAndProcess() {
        Uri uri = null;
        try {
            uri = findRecentImage();
        } catch (Exception e) {
            status("读相册失败：" + e.getMessage());
            return;
        }
        if (uri == null) {
            status("相册里没有照片");
            return;
        }
        List<Uri> uris = new ArrayList<>();
        uris.add(uri);
        process(uris, false);
    }

    private Uri findRecentImage() {
        String[] projection = { MediaStore.MediaColumns._ID };
        String order = MediaStore.MediaColumns.DATE_ADDED + " DESC";
        // Android 14 起不接受把 LIMIT 写在 sortOrder 里，要用 Bundle 查询参数
        if (Build.VERSION.SDK_INT >= 26) {
            Bundle args = new Bundle();
            args.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, order);
            args.putInt(ContentResolver.QUERY_ARG_LIMIT, 1);
            try (Cursor cursor = getContentResolver().query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, projection, args, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    return ContentUris.withAppendedId(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0));
                }
                return null;
            } catch (Exception ignored) {
                // 个别 ROM 不认识 Bundle 参数，退回普通查询取第一条
            }
        }
        try (Cursor cursor = getContentResolver().query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, projection, null, null, order)) {
            if (cursor != null && cursor.moveToFirst()) {
                return ContentUris.withAppendedId(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0));
            }
        }
        return null;
    }

    // ── 处理 ──────────────────────────────────────────────────────────────

    private boolean overwriteEnabled() {
        return overwriteBox != null && overwriteBox.isChecked();
    }

    private void process(final List<Uri> uris, final boolean closeWhenDone) {
        if (busy || uris == null || uris.isEmpty()) {
            return;
        }
        final boolean overwrite = overwriteEnabled();
        if (overwrite) {
            new AlertDialog.Builder(this)
                    .setTitle("覆盖原图？")
                    .setMessage("会直接改写原图文件本身（不删除、不新建）："
                            + "相册、文件夹、文件名都不变，但原图内容无法恢复。"
                            + "系统会提示允许修改一次。建议先确认原图已备份。")
                    .setPositiveButton("继续覆盖", new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface dialog, int which) {
                            beginProcess(uris, closeWhenDone, true);
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        beginProcess(uris, closeWhenDone, false);
    }

    private void beginProcess(List<Uri> uris, boolean closeWhenDone, boolean overwrite) {
        if (!hasMediaPermission()) {
            pendingUris = uris;
            pendingClose = closeWhenDone;
            pendingOverwrite = overwrite;
            requestMediaPermission();
            return;
        }
        startProcessing(uris, closeWhenDone, overwrite);
    }

    private void startProcessing(final List<Uri> uris, final boolean closeWhenDone,
                                 final boolean overwrite) {
        if (busy) {
            return;
        }
        if (!overwrite) {
            startWork(uris, closeWhenDone);
            return;
        }
        if (Build.VERSION.SDK_INT < 30) {
            status("覆盖原图需要 Android 11 及以上；这台系统不支持，请用副本模式");
            return;
        }
        // 覆盖 = 原地截断重写原图。为了数据安全：
        //   1) 写前把原文件备份到 App filesDir；写完校验大小；失败自动回滚。
        //   2) 进程被杀时备份还在，下次启动自动尝试写回（写不回就另存到下载目录）。
        //   3) 只处理能确认是同一张照片的媒体库条目，不猜。
        busy = true;
        showProgress("正在准备…");
        final List<Uri> sources = new ArrayList<>(uris);
        worker.execute(new Runnable() {
            @Override
            public void run() {
                final List<OverwriteJob> jobs = new ArrayList<>();
                final StringBuilder problems = new StringBuilder();
                for (Uri source : sources) {
                    try {
                        MediaStoreSink.Target sourceMeta =
                                MediaStoreSink.resolve(getContentResolver(), source, -1);
                        Uri item = toMediaStoreItemUri(source);
                        if (item == null) {
                            item = MediaStoreSink.findMediaItemUri(getContentResolver(), source);
                        }
                        if (item == null) {
                            problems.append("· 找不到这张照片在相册里的记录（可能是别的 App 的临时分享文件）\n");
                            continue;
                        }
                        String itemName = MediaStoreSink.displayNameOf(getContentResolver(), item);
                        String sourceName = sourceMeta.displayName;
                        if (itemName != null && sourceName != null && !itemName.equals(sourceName)) {
                            problems.append("· 选中的文件和相册记录不是同一张（同名不同文件），已跳过\n");
                            continue;
                        }
                        MediaStoreSink.Target itemMeta =
                                MediaStoreSink.resolve(getContentResolver(), item, -1);
                        if (itemMeta.displayName == null) {
                            itemMeta.displayName = itemName;
                        }
                        int peeked = peekType(item);
                        if (peeked == MetaStripper.TYPE_HEIC || peeked == MetaStripper.TYPE_AVIF) {
                            problems.append("· HEIC/AVIF 只能副本模式（会转成 JPG），已跳过\n");
                            continue;
                        }
                        OverwriteJob job = new OverwriteJob();
                        job.itemUri = item;
                        job.target = itemMeta;
                        jobs.add(job);
                    } catch (Exception e) {
                        problems.append("· ")
                                .append(e.getMessage() == null ? "读取失败" : e.getMessage())
                                .append('\n');
                    }
                }
                final String problemText = problems.toString();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        busy = false;
                        dismissProgress();
                        if (jobs.isEmpty()) {
                            status("无法覆盖：没有可处理的照片\n" + problemText);
                            return;
                        }
                        if (!problemText.isEmpty()) {
                            status("有部分照片跳过：\n" + problemText);
                        }
                        List<Uri> items = new ArrayList<>();
                        for (OverwriteJob job : jobs) {
                            items.add(job.itemUri);
                        }
                        try {
                            PendingIntent request = MediaStore.createWriteRequest(
                                    getContentResolver(), items);
                            pendingJobs = jobs;
                            pendingWriteClose = closeWhenDone;
                            startIntentSenderForResult(request.getIntentSender(), REQ_WRITE,
                                    null, 0, 0, 0);
                        } catch (Exception e) {
                            status("申请修改权限失败：" + e.getMessage());
                        }
                    }
                });
            }
        });
    }

    /** 一条覆盖任务：目标媒体条目 + 它的相册信息（用于重扫路径）。 */
    private static final class OverwriteJob {
        Uri itemUri;
        MediaStoreSink.Target target;
    }

    private void runOverwriteJobs(final List<OverwriteJob> jobs, final boolean closeWhenDone) {
        busy = true;
        showProgress("正在写回 0/" + jobs.size() + "…");
        worker.execute(new Runnable() {
            @Override
            public void run() {
                int ok = 0;
                int fail = 0;
                StringBuilder errors = new StringBuilder();
                final List<String> scanPaths = new ArrayList<>();
                for (int i = 0; i < jobs.size(); i++) {
                    final int index = i + 1;
                    final int total = jobs.size();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            updateProgress("正在写回 " + index + "/" + total + "…");
                        }
                    });
                    OverwriteJob job = jobs.get(i);
                    byte[] raw = null;
                    boolean writeAttempted = false;
                    boolean backupSaved = false;
                    try {
                        raw = readBytes(job.itemUri);
                        int type = MetaStripper.detect(raw);
                        if (type == MetaStripper.TYPE_HEIC || type == MetaStripper.TYPE_AVIF) {
                            throw new java.io.IOException(
                                    "HEIC/AVIF 不支持覆盖原图，请用副本模式（会转成 JPG）");
                        }
                        byte[] clean = MetaStripper.strip(raw); // 可能抛异常：此时还没动过原图
                        backupSaved = OverwriteBackup.save(MainActivity.this, job.itemUri, raw);
                        if (!backupSaved) {
                            throw new java.io.IOException("备份失败，已跳过（原图未改动）");
                        }
                        writeAttempted = true;
                        OverwriteBackup.markWriting(MainActivity.this, job.itemUri);
                        MediaStoreSink.replaceInPlace(getContentResolver(), job.itemUri, clean);
                        // 写完必须读回来校验：大小可能异步更新，直接比字节最可靠
                        byte[] writtenBack = readBytes(job.itemUri);
                        if (!java.util.Arrays.equals(writtenBack, clean)) {
                            throw new java.io.IOException("写入后校验不一致");
                        }
                        OverwriteBackup.markDone(MainActivity.this, job.itemUri);
                        OverwriteBackup.clear(MainActivity.this, job.itemUri);
                        ok++;
                        String path = job.target == null ? null
                                : job.target.queryPath(getContentResolver(), job.itemUri);
                        if (path != null) {
                            scanPaths.add(path);
                        }
                    } catch (Exception | OutOfMemoryError e) {
                        fail++;
                        String detail = e instanceof OutOfMemoryError
                                ? "图片太大，内存不足"
                                : (e.getMessage() == null ? "写入失败" : e.getMessage());
                        if (writeAttempted && raw != null) {
                            // 只有真的写过原图才回滚，避免“没写过却用 wt 再截断一次”
                            try {
                                MediaStoreSink.replaceInPlace(
                                        getContentResolver(), job.itemUri, raw);
                                OverwriteBackup.clear(MainActivity.this, job.itemUri);
                                detail += "（已自动回滚成原图）";
                            } catch (Exception rollbackError) {
                                detail += backupSaved
                                        ? "（已备份原图，下次打开 App 会自动恢复）"
                                        : "（备份也失败了，请检查这张照片）";
                            }
                        }
                        errors.append("· ").append(detail).append('\n');
                    }
                }
                final int okCount = ok;
                final int failCount = fail;
                final String errorText = errors.toString();
                final boolean close = closeWhenDone;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        busy = false;
                        dismissProgress();
                        if (okCount > 0 && !scanPaths.isEmpty()) {
                            MediaScannerConnection.scanFile(MainActivity.this,
                                    scanPaths.toArray(new String[0]), null, null);
                        }
                        if (okCount > 0) {
                            String message = "已覆盖 " + okCount + " 张原图";
                            toast(message);
                            String scanNote = scanPaths.isEmpty()
                                    ? "（这次没能触发系统重扫）"
                                    : "（已请求系统重扫）";
                            status(message + "\n路径、相册、文件名都没变，文件里的元数据已清空" + scanNote
                                    + "。\n小米相册的自有缓存可能仍显示旧参数，需要相册重建索引才会更新。");
                        }
                        if (failCount > 0) {
                            toast(failCount + " 张没覆盖成功");
                            status("有 " + failCount + " 张没覆盖成功：\n" + errorText);
                        }
                        if (close) {
                            finish();
                        }
                    }
                });
            }
        });
    }

    /** 只读前 64 字节判断格式，用于覆盖前预检 HEIC/AVIF。 */
    private int peekType(Uri uri) {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) {
                return MetaStripper.TYPE_UNKNOWN;
            }
            byte[] head = new byte[64];
            int n = 0;
            int r;
            while (n < head.length && (r = in.read(head, n, head.length - n)) > 0) {
                n += r;
            }
            byte[] data = new byte[n];
            System.arraycopy(head, 0, data, 0, n);
            return MetaStripper.detect(data);
        } catch (Exception e) {
            return MetaStripper.TYPE_UNKNOWN;
        }
    }

    private boolean isMediaItemUri(Uri uri) {
        String authority = uri.getAuthority();
        String path = uri.getPath();
        return "media".equals(authority) && path != null && path.contains("/images/media/");
    }

    /** document://…/image:1234 → content://media/external/images/media/1234 */
    private Uri toMediaStoreItemUri(Uri uri) {
        if (uri == null) {
            return null;
        }
        if (isMediaItemUri(uri)) {
            return uri;
        }
        try {
            String documentId = android.provider.DocumentsContract.getDocumentId(uri);
            if (documentId != null) {
                int colon = documentId.indexOf(':');
                String kind = colon >= 0 ? documentId.substring(0, colon) : "";
                String rest = colon >= 0 ? documentId.substring(colon + 1) : documentId;
                if ("image".equals(kind) && rest.matches("\\d+")) {
                    return ContentUris.withAppendedId(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, Long.parseLong(rest));
                }
            }
        } catch (Exception ignored) {
            // 不是 document URI，交给按名字+大小回查
        }
        return null;
    }

    private void startWork(final List<Uri> uris, final boolean closeWhenDone) {
        busy = true;
        showProgress("正在处理 1/" + uris.size() + "…");
        worker.execute(new Runnable() {
            @Override
            public void run() {
                runProcessing(uris, closeWhenDone);
            }
        });
    }

    private void runProcessing(List<Uri> uris, boolean closeWhenDone) {
        int ok = 0;
        int fail = 0;
        int fallback = 0;
        int moved = 0;
        int converted = 0;
        StringBuilder errors = new StringBuilder();
        String lastAlbum = null;
        for (int i = 0; i < uris.size(); i++) {
            final int index = i + 1;
            final int total = uris.size();
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    updateProgress("正在处理 " + index + "/" + total + "…");
                }
            });
            Uri uri = uris.get(i);
            try {
                byte[] raw = readBytes(uri);
                int type = MetaStripper.detect(raw);
                boolean convertedType = type == MetaStripper.TYPE_HEIC
                        || type == MetaStripper.TYPE_AVIF;
                byte[] clean;
                if (convertedType) {
                    clean = HeicToJpeg.convert(raw);
                    type = MetaStripper.TYPE_JPEG;
                    clean = MetaStripper.strip(clean);
                } else {
                    clean = MetaStripper.strip(raw);
                }
                MediaStoreSink.Target target =
                        MediaStoreSink.resolve(getContentResolver(), uri, raw.length);
                MediaStoreSink.save(getContentResolver(), target, type, clean);
                ok++;
                if (convertedType) {
                    converted++;
                }
                lastAlbum = target.relativePath;
                if (!target.resolved) {
                    fallback++;
                }
            } catch (MetaStripper.UnsupportedFormatException e) {
                fail++;
                appendError(errors, e.getMessage());
            } catch (OutOfMemoryError e) {
                fail++;
                appendError(errors, "图片太大，内存不足");
            } catch (Exception e) {
                fail++;
                appendError(errors, e.getMessage() == null ? "处理失败" : e.getMessage());
            }
        }
        final int okCount = ok;
        final int failCount = fail;
        final int fallbackCount = fallback;
        final int movedCount = moved;
        final int convertedCount = converted;
        final String album = lastAlbum;
        final String errorText = errors.toString();
        final boolean close = closeWhenDone;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                busy = false;
                dismissProgress();
                if (okCount > 0) {
                    {
                        String albumName = album == null ? "" : "，相册：" + album.replaceAll("/$", "");
                        String message = "已保存 " + okCount + " 张干净副本" + albumName;
                        toast(message);
                        String note = fallbackCount > 0
                                ? "\n有 " + fallbackCount + " 张没认出来原相册，已放在相机相册。"
                                : "\n相册里应该已经能看到，和原图在同一个相册。";
                        if (convertedCount > 0) {
                            note += "\n其中 " + convertedCount + " 张是 HEIC/AVIF，已转成 JPG（有损）。";
                        }
                        status(message + note);
                    }
                }
                if (failCount > 0) {
                    toast(failCount + " 张没处理成功");
                    status("有 " + failCount + " 张没处理成功：\n" + errorText);
                }
                hintView.setText(okCount > 0
                        ? "副本文件名是 photo-clean-01 这种（扩展名跟随格式），不含拍摄时间。"
                        : "");
                if (close) {
                    finish();
                }
            }
        });
    }

    private void appendError(StringBuilder builder, String message) {
        builder.append("· ").append(message).append('\n');
    }

    private byte[] readBytes(Uri uri) throws IOException {
        String scheme = uri.getScheme();
        if ("file".equals(scheme)) {
            String path = uri.getPath();
            if (path == null) {
                throw new IOException("读不到文件路径");
            }
            try (InputStream in = new FileInputStream(path)) {
                return readFully(in);
            }
        }
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) {
                throw new IOException("打不开照片");
            }
            return readFully(in);
        }
    }

    private byte[] readFully(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[64 * 1024];
        int total = 0;
        int n;
        while ((n = in.read(buffer)) > 0) {
            total += n;
            if (total > MAX_BYTES) {
                throw new IOException("照片太大（超过 128 MB）");
            }
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    // ── 小工具 ────────────────────────────────────────────────────────────

    private void openGallery() {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                "vnd.android.cursor.dir/image");
        try {
            startActivity(intent);
        } catch (Exception first) {
            try {
                startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_GALLERY));
            } catch (Exception second) {
                status("没找到相册应用");
            }
        }
    }

    private void showProgress(String message) {
        progress = new ProgressDialog(this);
        progress.setMessage(message);
        progress.setCancelable(false);
        progress.show();
    }

    private void updateProgress(String message) {
        if (progress != null && progress.isShowing()) {
            progress.setMessage(message);
        }
    }

    private void dismissProgress() {
        if (progress != null && progress.isShowing()) {
            try {
                progress.dismiss();
            } catch (Exception ignored) {
                // 窗口已消失
            }
        }
        progress = null;
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void status(String message) {
        if (statusView != null) {
            statusView.setText(message);
        }
    }
}
