package com.ko.footballupdater.unit.photo;

import com.ko.footballupdater.photo.ImageScaling;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ImageScalingTest {

    /** One-pixel black and white stripes: nearest neighbour keeps only some of them, smooth scaling averages them to grey. */
    private static BufferedImage stripes(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < width; x++) {
            for (int y = 0; y < height; y++) {
                image.setRGB(x, y, x % 2 == 0 ? 0x000000 : 0xFFFFFF);
            }
        }
        return image;
    }

    @Test
    public void scale_largeReduction_averagesDetailInsteadOfDroppingIt() {
        BufferedImage scaled = ImageScaling.scale(stripes(2000, 400), 0.25);

        assertEquals(500, scaled.getWidth());
        assertEquals(100, scaled.getHeight());
        assertEquals(BufferedImage.TYPE_INT_RGB, scaled.getType());
        for (int x = 10; x < 490; x += 37) {
            int grey = scaled.getRGB(x, 50) & 0xFF;
            assertTrue(grey > 90 && grey < 165, "pixel " + x + " should be mid grey, was " + grey);
        }
    }

    @Test
    public void scale_enlargement_blendsEdges() {
        BufferedImage small = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 10; y++) {
            for (int x = 5; x < 10; x++) {
                small.setRGB(x, y, 0xFFFFFF);
            }
        }

        BufferedImage scaled = ImageScaling.scale(small, 10);

        assertEquals(100, scaled.getWidth());
        // A smooth edge has in-between values next to the boundary instead of a hard black to white step
        int nearEdge = scaled.getRGB(49, 50) & 0xFF;
        int justAfter = scaled.getRGB(51, 50) & 0xFF;
        assertTrue(nearEdge > 0 && nearEdge < 255 || justAfter > 0 && justAfter < 255, nearEdge + " / " + justAfter);
    }

    @Test
    public void writeJpeg_writesHighQualityFile(@TempDir Path dir) throws Exception {
        BufferedImage image = stripes(200, 200);
        File high = dir.resolve("high.jpg").toFile();
        File standard = dir.resolve("standard.jpg").toFile();

        ImageScaling.writeJpeg(image, high);
        ImageIO.write(image, "jpg", standard);

        BufferedImage read = ImageIO.read(high);
        assertEquals(200, read.getWidth());
        // Higher quality keeps more of the detail, so the file is larger than ImageIO's default
        assertTrue(high.length() > standard.length(), high.length() + " vs " + standard.length());
    }
}
