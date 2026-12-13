package io.github.ccch1mneyyy.cleanphoto;

/** 只含 Orientation 一条记录的最小 EXIF APP1 段（不含时间、设备、GPS）。纯 Java。 */
final class MinimalExif {

    private static final int TAG_ORIENTATION = 0x0112;

    private MinimalExif() {
    }

    static byte[] build(int orientation) {
        byte[] tiff = buildTiff(orientation);
        byte[] payload = new byte[6 + tiff.length]; // "Exif\0\0" + TIFF
        payload[0] = 'E';
        payload[1] = 'x';
        payload[2] = 'i';
        payload[3] = 'f';
        payload[4] = 0x00;
        payload[5] = 0x00;
        System.arraycopy(tiff, 0, payload, 6, tiff.length);
        int segmentLength = payload.length + 2; // 段长包含自身两个字节
        byte[] seg = new byte[2 + segmentLength];
        seg[0] = (byte) 0xFF;
        seg[1] = (byte) 0xE1;
        seg[2] = (byte) (segmentLength >> 8);
        seg[3] = (byte) segmentLength;
        System.arraycopy(payload, 0, seg, 4, payload.length);
        return seg;
    }

    /** 只含 Orientation 的裸 TIFF 数据（WebP 的 EXIF 块用这个格式，不带 APP1 头）。 */
    static byte[] buildTiff(int orientation) {
        // TIFF：大端，IFD0 只有 1 个条目
        byte[] tiff = new byte[8 + 2 + 12 + 4];
        tiff[0] = 'M';
        tiff[1] = 'M';
        tiff[2] = 0x00;
        tiff[3] = 0x2A;
        tiff[4] = 0x00;
        tiff[5] = 0x00;
        tiff[6] = 0x00;
        tiff[7] = 0x08; // IFD0 偏移 8
        tiff[8] = 0x00;
        tiff[9] = 0x01; // 1 个条目
        // 条目：tag, type=SHORT(3), count=1, value
        tiff[10] = (byte) (TAG_ORIENTATION >> 8);
        tiff[11] = (byte) TAG_ORIENTATION;
        tiff[12] = 0x00;
        tiff[13] = 0x03;
        tiff[14] = 0x00;
        tiff[15] = 0x00;
        tiff[16] = 0x00;
        tiff[17] = 0x01;
        tiff[18] = 0x00;
        tiff[19] = (byte) orientation;
        tiff[20] = 0x00;
        tiff[21] = 0x00;
        // 下一个 IFD 偏移 = 0
        tiff[22] = 0x00;
        tiff[23] = 0x00;
        tiff[24] = 0x00;
        tiff[25] = 0x00;
        return tiff;
    }
}
