package io.github.ccch1mneyyy.cleanphoto;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * 覆盖原图前的原文件备份（放在 filesDir，不会被当缓存清掉）。
 *
 * 状态文件：
 *   .bak     原图字节
 *   .uri     目标媒体 Uri
 *   .writing 已经准备写入（写入可能已经开始）
 *   .done    已经成功覆盖并校验通过
 *
 * 启动恢复规则：
 *   - 有 .done：成功过，清掉残留，不恢复；
 *   - 没有 .writing：还没开始写，原图应完好，清掉备份，不恢复；
 *   - 有 .writing 没有 .done：检查当前文件是否已经是完整图片（说明覆盖其实成功了），
 *     完整就清掉备份；不完整才写回原图；写不回就另存到下载目录；
 *     都失败时保留备份，绝不删。
 */
final class OverwriteBackup {

    private static final String TAG = "OverwriteBackup";

    private OverwriteBackup() {
    }

    private static File dir(Context context) {
        File dir = new File(context.getFilesDir(), "overwrite-backup");
        if (!dir.exists() && !dir.mkdirs()) {
            Log.w(TAG, "cannot create backup dir");
        }
        return dir;
    }

    private static String key(Uri uri) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(uri.toString().getBytes("UTF-8"));
            StringBuilder builder = new StringBuilder();
            for (int i = 0; i < 12; i++) {
                builder.append(String.format("%02x", bytes[i]));
            }
            return builder.toString();
        } catch (Exception e) {
            return String.valueOf(uri.toString().hashCode());
        }
    }

    private static File file(Context context, Uri uri, String suffix) {
        return new File(dir(context), key(uri) + suffix);
    }

    /** 备份原图；返回是否成功。失败时调用方必须放弃覆盖。 */
    static boolean save(Context context, Uri uri, byte[] raw) {
        try {
            try (FileOutputStream out = new FileOutputStream(file(context, uri, ".bak"))) {
                out.write(raw);
                out.getFD().sync();
            }
            try (FileOutputStream out = new FileOutputStream(file(context, uri, ".uri"))) {
                out.write(uri.toString().getBytes("UTF-8"));
            }
            return true;
        } catch (Exception e) {
            Log.w(TAG, "save backup failed", e);
            // 清掉可能写了一半的备份文件，避免下次误判
            //noinspection ResultOfMethodCallIgnored
            file(context, uri, ".bak").delete();
            //noinspection ResultOfMethodCallIgnored
            file(context, uri, ".uri").delete();
            return false;
        }
    }

    /** 即将开始写原图（这之后崩溃才需要恢复）。 */
    static void markWriting(Context context, Uri uri) {
        writeMarker(context, uri, ".writing");
    }

    /** 写入并校验成功。 */
    static void markDone(Context context, Uri uri) {
        writeMarker(context, uri, ".done");
    }

    private static void writeMarker(Context context, Uri uri, String suffix) {
        try (FileOutputStream out = new FileOutputStream(file(context, uri, suffix))) {
            out.write('1');
            out.getFD().sync();
        } catch (Exception e) {
            Log.w(TAG, "write marker failed", e);
        }
    }

    static void clear(Context context, Uri uri) {
        for (String suffix : new String[] { ".bak", ".uri", ".writing", ".done" }) {
            //noinspection ResultOfMethodCallIgnored
            file(context, uri, suffix).delete();
        }
    }

    /** 启动恢复。返回 {写回张数, 另存张数, 无法恢复张数}。 */
    static int[] restorePending(Context context) {
        int restored = 0;
        int rescued = 0;
        int kept = 0;
        File dir = dir(context);
        File[] files = dir.listFiles();
        if (files == null) {
            return new int[] { 0, 0, 0 };
        }
        List<File> uriFiles = new ArrayList<>();
        for (File item : files) {
            if (item.getName().endsWith(".uri")) {
                uriFiles.add(item);
            }
        }
        for (File uriFile : uriFiles) {
            String base = uriFile.getName().substring(0, uriFile.getName().length() - 4);
            File bak = new File(dir, base + ".bak");
            File uriMarker = new File(dir, base + ".uri");
            File writing = new File(dir, base + ".writing");
            File done = new File(dir, base + ".done");
            if (!bak.exists()) {
                //noinspection ResultOfMethodCallIgnored
                uriMarker.delete();
                continue;
            }
            if (done.exists() || !writing.exists()) {
                // 已经成功，或者根本没开始写：原图不用恢复
                deleteAll(bak, uriMarker, writing, done);
                continue;
            }
            String uriText;
            try (InputStream in = new FileInputStream(uriFile)) {
                uriText = new String(readAll(in), "UTF-8").trim();
            } catch (Exception e) {
                kept++;
                continue;
            }
            Uri uri = Uri.parse(uriText);
            byte[] raw;
            try (InputStream in = new FileInputStream(bak)) {
                raw = readAll(in);
            } catch (Exception e) {
                kept++;
                continue;
            }
            // 写入过程中崩溃：先看当前文件是不是已经是一张完整图片（覆盖其实成功了）
            if (looksComplete(context, uri)) {
                deleteAll(bak, uriMarker, writing, done);
                continue;
            }
            boolean wroteBack = false;
            try (OutputStream out = context.getContentResolver().openOutputStream(uri, "wt")) {
                if (out != null) {
                    out.write(raw);
                    out.flush();
                    wroteBack = true;
                }
            } catch (Exception e) {
                Log.w(TAG, "restore failed", e);
            }
            if (wroteBack) {
                restored++;
                deleteAll(bak, uriMarker, writing, done);
                continue;
            }
            if (rescueToDownloads(context, raw, base)) {
                rescued++;
                deleteAll(bak, uriMarker, writing, done);
            } else {
                // 都失败：保留备份，下次启动再试，绝不删
                kept++;
            }
        }
        return new int[] { restored, rescued, kept };
    }

    private static void deleteAll(File... files) {
        for (File file : files) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    /** 当前文件是否已是一张结构完整的图片（能过 strip 校验就说明完整）。 */
    private static boolean looksComplete(Context context, Uri uri) {
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                return false;
            }
            byte[] current = readAll(in);
            MetaStripper.strip(current);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 用 MediaStore 往「下载/DSH-Go」里插一张恢复图；返回是否成功。 */
    private static boolean rescueToDownloads(Context context, byte[] raw, String base) {
        try {
            int type = MetaStripper.detect(raw);
            String extension = MetaStripper.extensionOf(type);
            String mime = MetaStripper.mimeOf(type);
            if (mime.endsWith("/*")) {
                mime = "image/jpeg";
                extension = ".jpg";
            }
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, "recovered-" + base + extension);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            // 图片只能写进 DCIM/Pictures；Download 会被 MediaStore 拒绝
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/DSH-Go");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri item = context.getContentResolver().insert(
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
            if (item == null) {
                return false;
            }
            try (OutputStream out = context.getContentResolver().openOutputStream(item)) {
                if (out == null) {
                    return false;
                }
                out.write(raw);
                out.flush();
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (context.getContentResolver().update(item, done, null, null) <= 0) {
                try {
                    context.getContentResolver().delete(item, null, null);
                } catch (Exception ignored) {
                    // 尽力清掉半成品
                }
                return false;
            }
            return true;
        } catch (Exception e) {
            Log.w(TAG, "rescue to downloads failed", e);
            return false;
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[64 * 1024];
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }
}
