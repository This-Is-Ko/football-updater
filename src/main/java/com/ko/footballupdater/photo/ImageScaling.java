package com.ko.footballupdater.photo;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.Iterator;

/**
 * Resizing and saving that keep photos sharp. Graphics2D draws scaled images with nearest neighbour by default,
 * which makes downscaled photos jagged and upscaled ones blocky, and ImageIO saves JPEGs at about 75% quality.
 */
public final class ImageScaling {

    /** JPEG quality for generated posts. Instagram compresses them again, so start high. */
    public static final float JPEG_QUALITY = 0.95f;

    private ImageScaling() {
    }

    /**
     * Scale the image by the factor as an RGB image. Large reductions are done in halving steps,
     * since one bicubic pass only samples a 4x4 area and skips detail (aliasing) below half size.
     */
    public static BufferedImage scale(BufferedImage image, double scale) {
        int targetWidth = Math.max(1, (int) Math.round(image.getWidth() * scale));
        int targetHeight = Math.max(1, (int) Math.round(image.getHeight() * scale));
        BufferedImage current = image;
        int width = image.getWidth();
        int height = image.getHeight();
        while (width / 2 >= targetWidth && height / 2 >= targetHeight) {
            width /= 2;
            height /= 2;
            current = draw(current, width, height);
        }
        if (current.getWidth() == targetWidth && current.getHeight() == targetHeight && current.getType() == BufferedImage.TYPE_INT_RGB) {
            return current;
        }
        return draw(current, targetWidth, targetHeight);
    }

    private static BufferedImage draw(BufferedImage source, int width, int height) {
        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = result.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        graphics.setRenderingHint(RenderingHints.KEY_COLOR_RENDERING, RenderingHints.VALUE_COLOR_RENDER_QUALITY);
        graphics.drawImage(source, 0, 0, width, height, null);
        graphics.dispose();
        return result;
    }

    /**
     * Write the image as a JPEG at {@link #JPEG_QUALITY}.
     */
    public static void writeJpeg(BufferedImage image, File file) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
        if (!writers.hasNext()) {
            throw new IOException("No JPEG writer available");
        }
        ImageWriter writer = writers.next();
        ImageWriteParam param = writer.getDefaultWriteParam();
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        param.setCompressionQuality(JPEG_QUALITY);
        BufferedImage rgb = image.getType() == BufferedImage.TYPE_INT_RGB ? image : draw(image, image.getWidth(), image.getHeight());
        try (ImageOutputStream out = ImageIO.createImageOutputStream(file)) {
            if (out == null) {
                throw new IOException("Cannot write " + file);
            }
            writer.setOutput(out);
            writer.write(null, new IIOImage(rgb, null, null), param);
        } finally {
            writer.dispose();
        }
    }
}
