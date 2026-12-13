package io.github.ccch1mneyyy.cleanphoto;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * 按字节去掉图片元数据，不重编码像素。
 * 纯 Java（不依赖 android.*），方便在 JVM 上直接测。
 */
public final class MetaStripper {

    public static final int TYPE_UNKNOWN = 0;
    public static final int TYPE_JPEG = 1;
    public static final int TYPE_PNG = 2;
    public static final int TYPE_WEBP = 3;
    public static final int TYPE_HEIC = 4;
    public static final int TYPE_AVIF = 5;

    public static final class UnsupportedFormatException extends Exception {
        public final int type;

        UnsupportedFormatException(int type, String message) {
            super(message);
            this.type = type;
        }
    }

    private MetaStripper() {
    }

    public static int detect(byte[] d) {
        if (d == null || d.length < 12) {
            return TYPE_UNKNOWN;
        }
        if ((d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8 && (d[2] & 0xFF) == 0xFF) {
            return TYPE_JPEG;
        }
        if ((d[0] & 0xFF) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G') {
            return TYPE_PNG;
        }
        if (d[0] == 'R' && d[1] == 'I' && d[2] == 'F' && d[3] == 'F'
                && d[8] == 'W' && d[9] == 'E' && d[10] == 'B' && d[11] == 'P') {
            return TYPE_WEBP;
        }
        if (d[4] == 'f' && d[5] == 't' && d[6] == 'y' && d[7] == 'p') {
            String brand = new String(d, 8, 4, StandardCharsets.US_ASCII);
            if (brand.equals("heic") || brand.equals("heix") || brand.equals("hevc")
                    || brand.equals("hevx") || brand.equals("heim") || brand.equals("heis")
                    || brand.equals("hevm") || brand.equals("hevs") || brand.equals("mif1")
                    || brand.equals("msf1") || brand.equals("avif") || brand.equals("avis")) {
                if (brand.equals("avif") || brand.equals("avis")) {
                    return TYPE_AVIF;
                }
                return TYPE_HEIC;
            }
        }
        return TYPE_UNKNOWN;
    }

    /** 去掉元数据后的图片字节；不是 JPEG/PNG 或结构不完整时抛异常。 */
    public static byte[] strip(byte[] data) throws UnsupportedFormatException {
        switch (detect(data)) {
            case TYPE_JPEG: {
                byte[] out = stripJpeg(data);
                if (out == null) {
                    throw new UnsupportedFormatException(TYPE_JPEG, "JPEG 结构不完整，已跳过");
                }
                return out;
            }
            case TYPE_PNG: {
                byte[] out = stripPng(data);
                if (out == null) {
                    throw new UnsupportedFormatException(TYPE_PNG, "PNG 结构不完整，已跳过");
                }
                return out;
            }
            case TYPE_HEIC:
                // 副本模式会先转成 JPG 再走到这里；覆盖模式不支持 HEIC
                throw new UnsupportedFormatException(TYPE_HEIC, "HEIC 不支持原地处理，请用副本模式");
            case TYPE_AVIF:
                throw new UnsupportedFormatException(TYPE_AVIF, "AVIF 不支持原地处理，请用副本模式");
            case TYPE_WEBP: {
                byte[] out = stripWebp(data);
                if (out == null) {
                    throw new UnsupportedFormatException(TYPE_WEBP, "WebP 结构不完整，已跳过");
                }
                return out;
            }
            default:
                throw new UnsupportedFormatException(TYPE_UNKNOWN, "不是可识别的图片");
        }
    }

    public static String mimeOf(int type) {
        if (type == TYPE_JPEG) {
            return "image/jpeg";
        }
        if (type == TYPE_PNG) {
            return "image/png";
        }
        if (type == TYPE_WEBP) {
            return "image/webp";
        }
        return "image/*";
    }

    public static String extensionOf(int type) {
        if (type == TYPE_PNG) {
            return ".png";
        }
        if (type == TYPE_WEBP) {
            return ".webp";
        }
        return ".jpg";
    }

    // ── JPEG ──────────────────────────────────────────────────────────────

    private static boolean isIccProfile(byte[] s, int start) {
        if (start + 12 > s.length) {
            return false;
        }
        byte[] magic = "ICC_PROFILE\u0000".getBytes(StandardCharsets.US_ASCII);
        for (int k = 0; k < magic.length; k++) {
            if (s[start + k] != magic[k]) {
                return false;
            }
        }
        return true;
    }

    /** 收集 JPEG 里所有 ICC_PROFILE 分段，按序号拼成完整 profile，抹完 cprt 再按原分段长度拆回。 */
    private static Map<Integer, byte[]> prepareIccSegments(byte[] s) {
        List<int[]> pieces = new ArrayList<>();
        int i = 2;
        while (i + 1 < s.length) {
            if ((s[i] & 0xFF) != 0xFF) {
                break;
            }
            int marker = s[i + 1] & 0xFF;
            if (marker == 0xFF) {
                i++;
                continue;
            }
            if (marker == 0xD9 || marker == 0xDA) {
                break;
            }
            if (marker >= 0xD0 && marker <= 0xD7) {
                i += 2;
                continue;
            }
            if (i + 4 > s.length) {
                break;
            }
            int length = ((s[i + 2] & 0xFF) << 8) | (s[i + 3] & 0xFF);
            int end = i + 2 + length;
            if (length < 2 || end > s.length) {
                break;
            }
            if (marker == 0xE2 && isIccProfile(s, i + 4) && length >= 16) {
                int seq = s[i + 16] & 0xFF;
                pieces.add(new int[] { i, end, seq });
            }
            i = end;
        }
        Map<Integer, byte[]> result = new HashMap<>();
        if (pieces.isEmpty()) {
            return result;
        }
        pieces.sort(new Comparator<int[]>() {
            @Override
            public int compare(int[] a, int[] b) {
                return Integer.compare(a[2], b[2]);
            }
        });
        int total = 0;
        for (int[] piece : pieces) {
            total += (piece[1] - piece[0] - 18);
        }
        if (total <= 0) {
            return result;
        }
        byte[] profile = new byte[total];
        int offset = 0;
        for (int[] piece : pieces) {
            int len = piece[1] - piece[0] - 18;
            System.arraycopy(s, piece[0] + 18, profile, offset, len);
            offset += len;
        }
        sanitizeIccInPlace(profile, 0, profile.length);
        int profileOffset = 0;
        for (int[] piece : pieces) {
            int len = piece[1] - piece[0] - 18;
            byte[] segment = new byte[18 + len];
            // 段头：FF E2 + 长度 + "ICC_PROFILE\0" + 序号 + 总数
            segment[0] = (byte) 0xFF;
            segment[1] = (byte) 0xE2;
            int segLength = 18 - 4 + len + 2; // 段长包含自身 2 字节
            segment[2] = (byte) (segLength >> 8);
            segment[3] = (byte) segLength;
            System.arraycopy(s, piece[0] + 4, segment, 4, 14);
            System.arraycopy(profile, profileOffset, segment, 18 - 4 + 4, len);
            profileOffset += len;
            result.put(piece[0], segment);
        }
        return result;
    }

    private static byte[] stripJpeg(byte[] s) {
        if (s.length < 4 || (s[0] & 0xFF) != 0xFF || (s[1] & 0xFF) != 0xD8) {
            return null;
        }
        Map<Integer, byte[]> iccSegments = prepareIccSegments(s);
        int orientation = OrientationProbe.orientation(s);
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length);
        out.write(0xFF);
        out.write(0xD8);
        // 有些照片靠 EXIF 的 Orientation 转正；去掉后会歪，所以只保留这一条。
        if (orientation >= 2 && orientation <= 8) {
            byte[] minimal = MinimalExif.build(orientation);
            out.write(minimal, 0, minimal.length);
        }
        int i = 2;
        while (i + 1 < s.length) {
            if ((s[i] & 0xFF) != 0xFF) {
                return null;
            }
            int marker = s[i + 1] & 0xFF;
            if (marker == 0xFF) {
                i++;
                continue;
            }
            if (marker == 0xD9) { // EOI
                out.write(s, i, 2);
                return out.toByteArray();
            }
            if (marker >= 0xD0 && marker <= 0xD7) {
                out.write(s, i, 2);
                i += 2;
                continue;
            }
            if (i + 4 > s.length) {
                return null;
            }
            int length = ((s[i + 2] & 0xFF) << 8) | (s[i + 3] & 0xFF);
            int end = i + 2 + length;
            if (length < 2 || end > s.length) {
                return null;
            }
            boolean keep;
            if (marker == 0xE1) {
                keep = false; // EXIF / XMP
            } else if (marker == 0xE2) {
                keep = isIccProfile(s, i + 4); // 只留 ICC 色彩配置
            } else if (marker >= 0xE3 && marker <= 0xEF) {
                keep = false; // 厂商私有段（小米 ALGO_COMMON 等）
            } else if (marker == 0xFE) {
                keep = false; // 注释
            } else {
                keep = true;
            }
            if (keep) {
                if (marker == 0xE2) {
                    byte[] prepared = iccSegments.get(i);
                    if (prepared != null) {
                        out.write(prepared, 0, prepared.length);
                    } else {
                        byte[] segment = sanitizeIcc(s, i, end);
                        out.write(segment, 0, segment.length);
                    }
                } else {
                    out.write(s, i, end - i);
                }
            }
            i = end;
            if (marker == 0xDA) {
                // SOS 之后是熵编码图像，直到 EOI 结束。
                // 有些手机（小米 MVIMG 动态照片）会在 EOI 后面追加一块元数据/视频，
                // 里面带机型号等信息，所以只拷到 EOI 为止，尾部一律丢弃。
                int eoi = findEoi(s, i);
                if (eoi < 0) {
                    // 没有 EOI 说明文件被截断或结构异常；宁可处理失败，也不能输出坏图
                    return null;
                }
                out.write(s, i, eoi + 2 - i);
                return out.toByteArray();
            }
        }
        return null;
    }

    /** 在扫描数据里找 EOI（熵编码数据里 0xFF 必须转义，所以 0xFFD9 只会是真正的 EOI）。 */
    private static int findEoi(byte[] s, int from) {
        for (int k = from; k + 1 < s.length; k++) {
            if ((s[k] & 0xFF) == 0xFF && (s[k + 1] & 0xFF) == 0xD9) {
                return k;
            }
        }
        return -1;
    }

    /**
     * ICC 色彩配置里的版权文本（如 "Copyright Xiaomi Communications Co., Ltd."）属于厂商信息。
     * 只处理 cprt：text 原地抹成空格；mluc 按记录清零 UTF-16 字符串。
     * desc 等其它标签不动，避免把颜色配置描述也清空或破坏 profile。
     */
    private static void sanitizeIccInPlace(byte[] buf, int profileBase, int limit) {
        if (limit - profileBase < 132) {
            return;
        }
        long tagCount = readUInt32(buf, profileBase + 128);
        for (int t = 0; t < tagCount; t++) {
            int entry = profileBase + 132 + t * 12;
            if (entry + 12 > limit) {
                break;
            }
            boolean isCprt = buf[entry] == 'c' && buf[entry + 1] == 'p' && buf[entry + 2] == 'r'
                    && buf[entry + 3] == 't';
            boolean isDesc = buf[entry] == 'd' && buf[entry + 1] == 'e' && buf[entry + 2] == 's'
                    && buf[entry + 3] == 'c';
            if (!isCprt && !isDesc) {
                continue;
            }
            long offset = readUInt32(buf, entry + 4);
            long size = readUInt32(buf, entry + 8);
            long dataStart = profileBase + offset;
            long dataEnd = Math.min(limit, dataStart + size);
            if (dataStart < 0 || dataStart + 8 > dataEnd) {
                continue;
            }
            boolean isText = buf[(int) dataStart] == 't' && buf[(int) dataStart + 1] == 'e'
                    && buf[(int) dataStart + 2] == 'x' && buf[(int) dataStart + 3] == 't';
            if (isText) {
                for (long k = dataStart + 8; k < dataEnd; k++) {
                    if (buf[(int) k] != 0) {
                        buf[(int) k] = ' ';
                    }
                }
            } else if (buf[(int) dataStart] == 'm' && buf[(int) dataStart + 1] == 'l'
                    && buf[(int) dataStart + 2] == 'u' && buf[(int) dataStart + 3] == 'c') {
                // mluc：count(4) + recordSize(4) + 每条记录(语言2+国家2+长度4+偏移4) + UTF-16BE 字符串
                // 只把字符串内容清零，保留记录结构/长度/偏移，避免破坏 profile
                if (dataStart + 16 > dataEnd) {
                    continue;
                }
                long count = readUInt32(buf, (int) dataStart + 8);
                long recordSize = readUInt32(buf, (int) dataStart + 12);
                if (count > 0 && count < 64 && recordSize >= 12) {
                    for (int r = 0; r < count; r++) {
                        long record = dataStart + 16 + r * recordSize;
                        if (record + 12 > dataEnd) {
                            break;
                        }
                        long textLen = readUInt32(buf, (int) record + 4);
                        long textOffset = readUInt32(buf, (int) record + 8);
                        long textStart = dataStart + textOffset;
                        long textEnd = textStart + textLen;
                        if (textStart < dataStart || textEnd > dataEnd || textEnd < textStart) {
                            continue;
                        }
                        for (long k = textStart; k < textEnd; k++) {
                            buf[(int) k] = 0;
                        }
                    }
                }
            }
        }
    }

    /** JPEG 的 APP2 段：带 "ICC_PROFILE\0"+序号+总数 前缀，ICC 数据从 18 字节开始。 */
    private static byte[] sanitizeIcc(byte[] s, int start, int end) {
        byte[] out = new byte[end - start];
        System.arraycopy(s, start, out, 0, out.length);
        sanitizeIccInPlace(out, 18, out.length);
        return out;
    }

    private static long readUInt32(byte[] s, int at) {
        return ((long) (s[at] & 0xFF) << 24) | ((s[at + 1] & 0xFF) << 16)
                | ((s[at + 2] & 0xFF) << 8) | (s[at + 3] & 0xFF);
    }

    // ── WebP（RIFF 容器，无损去掉 EXIF/XMP 块） ─────────────────────────────

    private static long readLE32(byte[] s, int at) {
        return (long) (s[at] & 0xFF) | ((long) (s[at + 1] & 0xFF) << 8)
                | ((long) (s[at + 2] & 0xFF) << 16) | ((long) (s[at + 3] & 0xFF) << 24);
    }

    private static void writeLE32(byte[] s, int at, long value) {
        s[at] = (byte) (value & 0xFF);
        s[at + 1] = (byte) ((value >> 8) & 0xFF);
        s[at + 2] = (byte) ((value >> 16) & 0xFF);
        s[at + 3] = (byte) ((value >> 24) & 0xFF);
    }

    private static byte[] buildWebpChunk(String fourcc, byte[] data) {
        byte[] out = new byte[8 + data.length + (data.length & 1)];
        byte[] id = fourcc.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(id, 0, out, 0, 4);
        writeLE32(out, 4, data.length);
        System.arraycopy(data, 0, out, 8, data.length);
        return out;
    }

    /** 从 WebP 的 EXIF 块里读方向（WebP 的 EXIF 是裸 TIFF，可能带或不带 "Exif\0\0" 前缀）。 */
    private static int webpOrientation(byte[] s, int from, int limit) {
        int i = from;
        while (i + 8 <= limit) {
            String fourcc = new String(s, i, 4, StandardCharsets.US_ASCII);
            long size = readLE32(s, i + 4);
            long end = (long) i + 8 + size;
            if (size < 0 || end > limit) {
                return 1;
            }
            if ("EXIF".equals(fourcc)) {
                int offset = i + 8;
                int len = (int) size;
                if (len >= 6 && s[offset] == 'E' && s[offset + 1] == 'x' && s[offset + 2] == 'i'
                        && s[offset + 3] == 'f' && s[offset + 4] == 0 && s[offset + 5] == 0) {
                    offset += 6;
                    len -= 6;
                }
                if (len >= 8) {
                    byte[] tiff = new byte[len];
                    System.arraycopy(s, offset, tiff, 0, len);
                    return OrientationProbe.fromTiff(tiff);
                }
                return 1;
            }
            i = (int) end + ((size & 1) == 1 ? 1 : 0);
        }
        return 1;
    }

    private static byte[] stripWebp(byte[] s) {
        if (s.length < 12
                || s[0] != 'R' || s[1] != 'I' || s[2] != 'F' || s[3] != 'F'
                || s[8] != 'W' || s[9] != 'E' || s[10] != 'B' || s[11] != 'P') {
            return null;
        }
        long riffSize = readLE32(s, 4);
        long riffEnd = 8 + riffSize;
        // RIFF 声明长度必须正好等于文件长度，避免把容器外的数据当成块带出来
        if (riffSize < 4 || riffEnd != s.length) {
            return null;
        }
        int limit = (int) riffEnd;
        int orientation = webpOrientation(s, 12, limit);

        ByteArrayOutputStream body = new ByteArrayOutputStream(limit);
        body.write(s, 8, 4); // "WEBP"
        int i = 12;
        int vp8xFlagsAt = -1;
        boolean hasIccp = false;
        boolean hasImage = false;
        while (i + 8 <= limit) {
            String fourcc = new String(s, i, 4, StandardCharsets.US_ASCII);
            long size = readLE32(s, i + 4);
            long end = (long) i + 8 + size;
            if (size < 0 || end > limit) {
                return null;
            }
            if ("VP8 ".equals(fourcc) && size < 10) {
                return null;
            }
            if ("VP8L".equals(fourcc) && size < 5) {
                return null;
            }
            if ("VP8 ".equals(fourcc) || "VP8L".equals(fourcc) || "ANMF".equals(fourcc)) {
                hasImage = true;
            }
            if ("ICCP".equals(fourcc)) {
                hasIccp = true;
            }
            if ("VP8X".equals(fourcc) && size != 10) {
                return null;
            }
            boolean keep = !"EXIF".equals(fourcc) && !"XMP ".equals(fourcc);
            if (keep) {
                int entryStart = body.size();
                body.write(s, i, 8);
                if ("ICCP".equals(fourcc)) {
                    byte[] profile = new byte[(int) size];
                    System.arraycopy(s, i + 8, profile, 0, profile.length);
                    sanitizeIccInPlace(profile, 0, profile.length);
                    body.write(profile, 0, profile.length);
                } else {
                    body.write(s, i + 8, (int) size);
                }
                if ((size & 1) == 1) {
                    body.write(0); // RIFF 块按偶数字节对齐
                }
                if ("VP8X".equals(fourcc)) {
                    vp8xFlagsAt = entryStart + 8;
                }
            }
            i = (int) end + ((size & 1) == 1 ? 1 : 0);
        }
        if (i != limit || !hasImage) {
            return null;
        }
        boolean keepOrientation = orientation >= 2 && orientation <= 8 && vp8xFlagsAt >= 0;
        if (keepOrientation) {
            // 只补一条 Orientation 的最小 EXIF，其余元数据仍然不保留
            byte[] minimal = buildWebpChunk("EXIF", MinimalExif.buildTiff(orientation));
            body.write(minimal, 0, minimal.length);
        }
        byte[] outBody = body.toByteArray();
        // VP8X 标志位：ICC=0x20, Alpha=0x10, EXIF=0x08, XMP=0x04, Animation=0x02
        if (vp8xFlagsAt >= 0 && vp8xFlagsAt < outBody.length) {
            int flags = outBody[vp8xFlagsAt] & 0xFF;
            flags &= ~(0x08 | 0x04);
            if (keepOrientation) {
                flags |= 0x08;
            }
            if (hasIccp) {
                flags |= 0x20;
            } else {
                flags &= ~0x20;
            }
            outBody[vp8xFlagsAt] = (byte) flags;
        }
        byte[] out = new byte[8 + outBody.length];
        out[0] = 'R';
        out[1] = 'I';
        out[2] = 'F';
        out[3] = 'F';
        writeLE32(out, 4, outBody.length);
        System.arraycopy(outBody, 0, out, 8, outBody.length);
        return out;
    }

    // ── PNG ───────────────────────────────────────────────────────────────

    private static boolean isDroppedPngChunk(String type) {
        return type.equals("tEXt") || type.equals("zTXt") || type.equals("iTXt")
                || type.equals("eXIf") || type.equals("tIME");
    }

    private static void writePngChunk(ByteArrayOutputStream out, String type, byte[] data) {
        int length = data.length;
        out.write((length >>> 24) & 0xFF);
        out.write((length >>> 16) & 0xFF);
        out.write((length >>> 8) & 0xFF);
        out.write(length & 0xFF);
        byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
        out.write(typeBytes, 0, 4);
        out.write(data, 0, data.length);
        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        crc.update(data);
        long value = crc.getValue();
        out.write((int) ((value >>> 24) & 0xFF));
        out.write((int) ((value >>> 16) & 0xFF));
        out.write((int) ((value >>> 8) & 0xFF));
        out.write((int) (value & 0xFF));
    }

    /** iCCP = 配置名 + 0 + 压缩方法(0=zlib) + 压缩后的 ICC profile；解压抹文本后再压回去。 */
    private static byte[] sanitizeIccp(byte[] data) {
        int nameEnd = -1;
        for (int k = 0; k < Math.min(data.length, 80); k++) {
            if (data[k] == 0) {
                nameEnd = k;
                break;
            }
        }
        if (nameEnd < 1 || nameEnd + 2 >= data.length || data[nameEnd + 1] != 0) {
            return null;
        }
        int compressedStart = nameEnd + 2;
        Inflater inflater = new Inflater();
        Deflater deflater = new Deflater();
        try {
            inflater.setInput(data, compressedStart, data.length - compressedStart);
            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            while (!inflater.finished()) {
                int n = inflater.inflate(buffer);
                if (n == 0) {
                    return null; // 输入截断/需要字典，不能拿半截 profile 重压
                }
                raw.write(buffer, 0, n);
                if (raw.size() > 8 * 1024 * 1024) {
                    return null;
                }
            }
            if (!inflater.finished()) {
                return null;
            }
            byte[] profile = raw.toByteArray();
            if (profile.length < 132) {
                return null;
            }
            sanitizeIccInPlace(profile, 0, profile.length);
            deflater.setInput(profile);
            deflater.finish();
            ByteArrayOutputStream compressed = new ByteArrayOutputStream();
            while (!deflater.finished()) {
                int n = deflater.deflate(buffer);
                compressed.write(buffer, 0, n);
            }
            byte[] compressedBytes = compressed.toByteArray();
            byte[] out = new byte[nameEnd + 2 + compressedBytes.length];
            System.arraycopy(data, 0, out, 0, nameEnd + 2);
            System.arraycopy(compressedBytes, 0, out, nameEnd + 2, compressedBytes.length);
            return out;
        } catch (Exception e) {
            return null;
        } finally {
            inflater.end();
            deflater.end();
        }
    }

    private static byte[] stripPng(byte[] s) {
        if (s.length < 8 + 12 || (s[0] & 0xFF) != 0x89 || s[1] != 'P' || s[2] != 'N' || s[3] != 'G') {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length);
        out.write(s, 0, 8);
        int i = 8;
        while (i + 12 <= s.length) {
            int length = ((s[i] & 0xFF) << 24) | ((s[i + 1] & 0xFF) << 16)
                    | ((s[i + 2] & 0xFF) << 8) | (s[i + 3] & 0xFF);
            if (length < 0 || (long) i + 12 + length > s.length) {
                return null;
            }
            String type = new String(s, i + 4, 4, StandardCharsets.US_ASCII);
            if (type.equals("iCCP")) {
                byte[] data = new byte[length];
                System.arraycopy(s, i + 8, data, 0, length);
                byte[] fixed = sanitizeIccp(data);
                if (fixed != null) {
                    writePngChunk(out, "iCCP", fixed);
                } else {
                    out.write(s, i, 12 + length);
                }
            } else if (!isDroppedPngChunk(type)) {
                out.write(s, i, 12 + length);
            }
            i += 12 + length;
            if (type.equals("IEND")) {
                return out.toByteArray();
            }
        }
        return null;
    }
}
