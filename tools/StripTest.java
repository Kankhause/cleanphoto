package io.github.ccch1mneyyy.cleanphoto;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * JVM 端测试入口（不依赖 Android）：
 *   java -cp build/test-classes io.github.ccch1mneyyy.cleanphoto.StripTest 图片1 图片2 ...
 * 每张输入生成同名 .clean.jpg / .clean.png，并打印大小与格式。
 */
public final class StripTest {

    private StripTest() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.out.println("用法: StripTest <图片>...");
            System.exit(1);
        }
        int failed = 0;
        for (String arg : args) {
            Path input = Paths.get(arg);
            byte[] raw = Files.readAllBytes(input);
            int type = MetaStripper.detect(raw);
            try {
                byte[] clean = MetaStripper.strip(raw);
                String name = input.getFileName().toString();
                String base = name.replaceAll("\\.[^.]+$", "");
                String extension = MetaStripper.extensionOf(type);
                Path output = input.resolveSibling(base + ".clean" + extension);
                Files.write(output, clean);
                System.out.println("OK   " + name + "  type=" + type
                        + "  " + raw.length + " -> " + clean.length
                        + "  (" + String.format("%.1f", (1 - (double) clean.length / raw.length) * 100) + "% 省)  -> "
                        + output.getFileName());
            } catch (MetaStripper.UnsupportedFormatException e) {
                failed++;
                System.out.println("SKIP " + input.getFileName() + "  type=" + type + "  " + e.getMessage());
            }
        }
        if (failed > 0) {
            System.exit(2);
        }
    }
}
