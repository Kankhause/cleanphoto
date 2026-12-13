package io.github.ccch1mneyyy.cleanphoto;

/** 读 JPEG 里的 EXIF Orientation（1–8，读不到按 1 处理）。纯 Java。 */
final class OrientationProbe {

    private OrientationProbe() {
    }

    static int orientation(byte[] s) {
        if (s.length < 4 || (s[0] & 0xFF) != 0xFF || (s[1] & 0xFF) != 0xD8) {
            return 1;
        }
        int i = 2;
        while (i + 4 <= s.length) {
            if ((s[i] & 0xFF) != 0xFF) {
                return 1;
            }
            int marker = s[i + 1] & 0xFF;
            if (marker == 0xFF) {
                i++;
                continue;
            }
            if (marker == 0xD8 || (marker >= 0xD0 && marker <= 0xD7)) {
                i += 2;
                continue;
            }
            if (marker == 0xDA || marker == 0xD9) {
                return 1;
            }
            int length = ((s[i + 2] & 0xFF) << 8) | (s[i + 3] & 0xFF);
            int start = i + 4;
            int end = i + 2 + length;
            if (length < 2 || end > s.length) {
                return 1;
            }
            if (marker == 0xE1 && start + 6 <= end
                    && s[start] == 'E' && s[start + 1] == 'x' && s[start + 2] == 'i'
                    && s[start + 3] == 'f' && s[start + 4] == 0 && s[start + 5] == 0) {
                return tiffOrientation(s, start + 6, end);
            }
            i = end;
        }
        return 1;
    }

    /** 直接解析一段裸 TIFF（WebP 的 EXIF 块/PNG 的 eXIf 用）。 */
    static int fromTiff(byte[] tiff) {
        return tiffOrientation(tiff, 0, tiff.length);
    }

    private static int tiffOrientation(byte[] s, int offset, int limit) {
        if (limit - offset < 8) {
            return 1;
        }
        boolean little = s[offset] == 'I' && s[offset + 1] == 'I';
        if (!little && !(s[offset] == 'M' && s[offset + 1] == 'M')) {
            return 1;
        }
        int ifd = readInt(s, offset + 4, little);
        if (ifd < 8 || offset + ifd + 2 > limit) {
            return 1;
        }
        int count = readShort(s, offset + ifd, little);
        for (int k = 0; k < count; k++) {
            int entry = offset + ifd + 2 + k * 12;
            if (entry + 12 > limit) {
                break;
            }
            if (readShort(s, entry, little) == 0x0112) {
                return readShort(s, entry + 8, little);
            }
        }
        return 1;
    }

    private static int readShort(byte[] s, int at, boolean little) {
        int a = s[at] & 0xFF;
        int b = s[at + 1] & 0xFF;
        return little ? (b << 8) | a : (a << 8) | b;
    }

    private static int readInt(byte[] s, int at, boolean little) {
        int a = s[at] & 0xFF;
        int b = s[at + 1] & 0xFF;
        int c = s[at + 2] & 0xFF;
        int d = s[at + 3] & 0xFF;
        return little ? (d << 24) | (c << 16) | (b << 8) | a : (a << 24) | (b << 16) | (c << 8) | d;
    }
}
