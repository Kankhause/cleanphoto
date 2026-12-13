package io.github.ccch1mneyyy.cleanphoto;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import java.io.IOException;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.Set;

/**
 * 把干净副本写进相册：走 MediaStore 正规插入（IS_PENDING → 写完置 0），
 * 系统会自动登记，相册立刻能看到，且落在原图同一个相册目录。
 */
final class MediaStoreSink {

    static final class Target {
        String volume = MediaStore.VOLUME_EXTERNAL_PRIMARY;
        String relativePath = "DCIM/Camera/";
        String displayName;
        /** true = 找到了原图真正所在的相册目录；false = 没识别出来，用了兜底目录 */
        boolean resolved;

        /** true = 原图在 Download 等相册不允许写入的目录，副本被放到了 DCIM/Camera */
        boolean movedFromUnsupportedDir;

        /** 主存储里的真实文件路径（用于让系统重新扫描这张图）；其它卷返回 null。 */
        String externalPath() {
            if (displayName == null || displayName.isEmpty()) {
                return null;
            }
            // content://media/external/... 的卷名是 external，主卷有的是 external_primary，两者都指向主存储
            boolean primary = MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(volume) || "external".equals(volume);
            if (!primary) {
                return null;
            }
            String rel = relativePath == null ? "" : relativePath;
            return "/storage/emulated/0/" + rel + displayName;
        }

        /** 通过媒体库查真实文件路径（比拼路径可靠，失败返回 null）。 */
        String queryPath(ContentResolver cr, Uri uri) {
            try (Cursor cursor = cr.query(uri,
                    new String[] { MediaStore.MediaColumns.DATA }, null, null, null)) {
                if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                    String path = cursor.getString(0);
                    if (path != null && !path.isEmpty()) {
                        return path;
                    }
                }
            } catch (Exception ignored) {
                // DATA 列在新系统上可能不可读，退回拼路径
            }
            return externalPath();
        }
    }

    private MediaStoreSink() {
    }

    static Target resolve(ContentResolver cr, Uri uri, long sizeBytes) {
        Target target = new Target();
        try {
            String volume = MediaStore.getVolumeName(uri);
            if (volume != null && !volume.isEmpty()) {
                target.volume = volume;
            }
        } catch (Exception ignored) {
            // 不是 MediaStore URI 时用主卷
        }
        boolean resolved = false;
        try {
            String[] projection = {
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    MediaStore.MediaColumns.DISPLAY_NAME,
            };
            try (Cursor cursor = cr.query(uri, projection, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int relIndex = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH);
                    int nameIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
                    if (relIndex >= 0 && !cursor.isNull(relIndex)) {
                        String rel = cursor.getString(relIndex);
                        if (rel != null && !rel.isEmpty()) {
                            target.relativePath = rel;
                            resolved = true;
                        }
                    }
                    if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                        target.displayName = cursor.getString(nameIndex);
                    }
                }
            }
        } catch (Exception ignored) {
            // 查不到就继续用别的办法找原目录
        }
        if (target.displayName == null) {
            // 系统文件选择器（SAF）的 URI 不认 RELATIVE_PATH，但都认 DISPLAY_NAME
            try (Cursor cursor = cr.query(uri,
                    new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
                if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                    target.displayName = cursor.getString(0);
                }
            } catch (Exception ignored) {
                // 拿不到名字就落默认目录
            }
        }
        // 按「文件名 + 大小」回查媒体库，找回原图所在目录
        if (!resolved && target.displayName != null && sizeBytes > 0) {
            String rel = findRelativePathByNameAndSize(cr, target.displayName, sizeBytes);
            if (rel != null) {
                target.relativePath = rel;
                resolved = true;
            }
        }
        if (target.volume == null) {
            target.volume = MediaStore.VOLUME_EXTERNAL_PRIMARY;
        }
        if (!target.relativePath.endsWith("/")) {
            target.relativePath = target.relativePath + "/";
        }
        target.resolved = resolved;
        return target;
    }

    private static boolean isAllowedImageDirectory(String relativePath) {
        String path = relativePath == null ? "" : relativePath.toLowerCase(java.util.Locale.US);
        return path.startsWith("dcim/") || path.startsWith("pictures/");
    }

    static String displayNameOf(ContentResolver cr, Uri uri) {
        try (Cursor cursor = cr.query(uri,
                new String[] { MediaStore.MediaColumns.DISPLAY_NAME }, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                return cursor.getString(0);
            }
        } catch (Exception ignored) {
            // 读不到就返回 null
        }
        return null;
    }

    static long sizeOf(ContentResolver cr, Uri uri) {
        try (Cursor cursor = cr.query(uri,
                new String[] { MediaStore.MediaColumns.SIZE }, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                return cursor.getLong(0);
            }
        } catch (Exception ignored) {
            // 读不到就返回 -1
        }
        return -1;
    }

    /** 把任意选中的图片定位到媒体库条目（用于申请"修改原图"权限）。 */
    static Uri findMediaItemUri(ContentResolver cr, Uri uri) {
        String name = null;
        long size = -1;
        try (Cursor cursor = cr.query(uri,
                new String[] { OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE }, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                    name = cursor.getString(nameIndex);
                }
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    size = cursor.getLong(sizeIndex);
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        if (name == null || name.isEmpty()) {
            return null;
        }
        Long found = null;
        try (Cursor cursor = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                new String[] { MediaStore.MediaColumns._ID, MediaStore.MediaColumns.SIZE },
                MediaStore.MediaColumns.DISPLAY_NAME + "=?", new String[] { name }, null)) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    if (size > 0 && !cursor.isNull(1) && cursor.getLong(1) != size) {
                        continue;
                    }
                    long id = cursor.getLong(0);
                    if (found != null && found != id) {
                        return null; // 同名同大小多处出现，别猜
                    }
                    found = id;
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        return found == null ? null
                : ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, found);
    }

    private static String findRelativePathByNameAndSize(ContentResolver cr, String displayName, long sizeBytes) {
        String[] projection = {
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.SIZE,
        };
        String selection = MediaStore.MediaColumns.DISPLAY_NAME + "=?";
        String[] args = { displayName };
        String found = null;
        try (Cursor cursor = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection, selection, args, null)) {
            if (cursor == null) {
                return null;
            }
            while (cursor.moveToNext()) {
                if (cursor.isNull(0)) {
                    continue;
                }
                long size = cursor.isNull(1) ? -1 : cursor.getLong(1);
                if (size != sizeBytes) {
                    continue;
                }
                String rel = cursor.getString(0);
                if (rel == null || rel.isEmpty()) {
                    continue;
                }
                if (found != null && !found.equals(rel)) {
                    return null; // 同名同大小多处出现，别猜
                }
                found = rel;
            }
        } catch (Exception ignored) {
            return null;
        }
        return found;
    }

    /** 写入一张，返回新条目的 Uri。失败抛异常，不留半成品。 */
    static Uri save(ContentResolver cr, Target target, int type, byte[] bytes) throws IOException {
        // 系统只允许把图片写进 DCIM 或 Pictures；原图在 Download/Documents 等目录时换到相机相册
        if (!isAllowedImageDirectory(target.relativePath)) {
            target.relativePath = "DCIM/Camera/";
            target.movedFromUnsupportedDir = true;
        }
        String extension = MetaStripper.extensionOf(type);
        String name = nextName(cr, target, extension);
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, MetaStripper.mimeOf(type));
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, target.relativePath);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);

        Uri item;
        try {
            item = cr.insert(MediaStore.Images.Media.getContentUri(target.volume), values);
        } catch (Exception e) {
            throw new IOException("相册拒绝了写入：" + e.getMessage());
        }
        if (item == null) {
            throw new IOException("相册拒绝了写入");
        }
        try {
            try (OutputStream out = cr.openOutputStream(item)) {
                if (out == null) {
                    throw new IOException("打不开写入通道");
                }
                out.write(bytes);
                out.flush();
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (cr.update(item, done, null, null) <= 0) {
                try {
                    cr.delete(item, null, null);
                } catch (Exception ignored) {
                    // 尽力清掉半成品
                }
                throw new IOException("发布新副本失败（可能在相册里不可见）");
            }
            return item;
        } catch (IOException | SecurityException e) {
            try {
                cr.delete(item, null, null);
            } catch (Exception ignored) {
                // 尽力清掉半成品
            }
            if (e instanceof IOException) {
                throw (IOException) e;
            }
            throw new IOException("写入失败：" + e.getMessage());
        }
    }

    /**
     * 原地改写原图文件（不删除、不新建条目）：用写入流截断重写，
     * 写完由调用方触发媒体库重新扫描，让系统重新读文件、刷新缓存的 EXIF。
     */
    static void replaceInPlace(ContentResolver cr, Uri uri, byte[] bytes) throws IOException {
        // 注意：不要在已发布的条目上设 IS_PENDING=1，进程被杀会让照片从相册消失。
        // 这里只做安全的原地截断改写，写完后由调用方触发一次媒体库重扫。
        try (OutputStream out = cr.openOutputStream(uri, "wt")) {
            if (out == null) {
                throw new IOException("打不开原图的写入通道");
            }
            out.write(bytes);
            out.flush();
        } catch (SecurityException e) {
            throw new IOException("没有修改原图的权限：" + e.getMessage());
        }
    }

    private static String nextName(ContentResolver cr, Target target, String extension) {
        Set<String> used = new HashSet<>();
        try {
            String[] projection = { MediaStore.MediaColumns.DISPLAY_NAME };
            String selection = MediaStore.MediaColumns.RELATIVE_PATH + "=?";
            try (Cursor cursor = cr.query(MediaStore.Images.Media.getContentUri(target.volume),
                    projection, selection, new String[] { target.relativePath }, null)) {
                if (cursor != null) {
                    while (cursor.moveToNext()) {
                        String name = cursor.getString(0);
                        if (name != null) {
                            used.add(name);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // 查不到已用名字时从 01 开始，冲突会被系统改名
        }
        for (int i = 1; i <= 999; i++) {
            String name = String.format("photo-clean-%02d%s", i, extension);
            if (!used.contains(name)) {
                return name;
            }
        }
        return "photo-clean-" + System.currentTimeMillis() + extension;
    }
}
