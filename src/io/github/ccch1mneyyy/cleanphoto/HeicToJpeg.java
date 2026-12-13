package io.github.ccch1mneyyy.cleanphoto;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * HEIC/AVIF → JPEG 转换（有损）。
 * 只在副本模式使用：复制一份 JPG，原文件不动。
 * HEIF 的方向可能记录在 irot/imir 或 EXIF 里，先读方向再烘进像素，避免转出来横/倒。
 */
final class HeicToJpeg {

    private HeicToJpeg() {
    }

    static byte[] convert(byte[] source) throws IOException {
        int orientation = readOrientation(source);
        Bitmap bitmap = decode(source, 1);
        if (bitmap == null) {
            bitmap = decode(source, 2); // 大图降采样再试一次，避免 48MP 直接把堆撑爆
        }
        if (bitmap == null) {
            throw new IOException("系统解不开这张 HEIC/AVIF（可能是特殊 HDR 变体）");
        }
        Bitmap rotated = applyOrientation(bitmap, orientation);
        if (rotated == null) {
            // 旋转也要再占一份内存；失败就降到 1/2 再试，不能静默输出未转正的图
            bitmap.recycle();
            bitmap = decode(source, 2);
            if (bitmap != null) {
                rotated = applyOrientation(bitmap, orientation);
            }
            if (rotated == null) {
                if (bitmap != null) {
                    bitmap.recycle();
                }
                throw new IOException("照片太大，转 JPG 时内存不足");
            }
        }
        if (rotated != bitmap) {
            bitmap.recycle();
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(source.length / 2 + 1024);
            if (!rotated.compress(Bitmap.CompressFormat.JPEG, 92, out)) {
                throw new IOException("转 JPG 失败");
            }
            return out.toByteArray();
        } finally {
            rotated.recycle();
        }
    }

    private static int readOrientation(byte[] data) {
        try (InputStream in = new ByteArrayInputStream(data)) {
            ExifInterface exif = new ExifInterface(in);
            return exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
        } catch (Exception e) {
            return 1;
        }
    }

    private static Bitmap decode(byte[] data, int sampleSize) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sampleSize;
        try {
            return BitmapFactory.decodeByteArray(data, 0, data.length, options);
        } catch (OutOfMemoryError e) {
            return null;
        }
    }

    private static Bitmap applyOrientation(Bitmap bitmap, int orientation) {
        if (orientation <= 1 || orientation > 8) {
            return bitmap;
        }
        Matrix matrix = new Matrix();
        switch (orientation) {
            case 2:
                matrix.setScale(-1, 1);
                break;
            case 3:
                matrix.setRotate(180);
                break;
            case 4:
                matrix.setScale(1, -1);
                break;
            case 5:
                matrix.setRotate(90);
                matrix.postScale(-1, 1);
                break;
            case 6:
                matrix.setRotate(90);
                break;
            case 7:
                matrix.setRotate(-90);
                matrix.postScale(-1, 1);
                break;
            case 8:
                matrix.setRotate(-90);
                break;
            default:
                return bitmap;
        }
        try {
            return Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(),
                    matrix, true);
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }
}
