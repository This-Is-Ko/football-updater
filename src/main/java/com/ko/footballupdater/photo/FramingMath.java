package com.ko.footballupdater.photo;

import com.ko.footballupdater.models.form.HorizontalTranslation;
import com.ko.footballupdater.models.form.ImageGenParams;
import com.ko.footballupdater.models.form.VerticalTranslation;

import java.awt.image.BufferedImage;

/**
 * Converts a point of interest into ImageGenParams for the standout background in ImageGeneratorService.
 * With forceScaleImage the shorter side is scaled to the canvas, so the visible window is a square
 * with the side of the shorter edge, moved along the longer edge by the offset (in source pixels).
 */
public final class FramingMath {

    private FramingMath() {
    }

    /**
     * @param subjectTop top of the subject in source pixels, kept in view for portrait photos (null to ignore)
     */
    public static ImageGenParams frameAround(int width, int height, double centerX, double centerY, Double subjectTop) {
        ImageGenParams params = new ImageGenParams();
        params.setForceScaleImage(true);
        if (width == height) {
            params.setImageHorizontalTranslation(HorizontalTranslation.NONE);
            params.setImageVerticalTranslation(VerticalTranslation.NONE);
            return params;
        }
        if (width > height) {
            int window = height;
            int offset = clamp((int) Math.round(centerX - window / 2.0), 0, width - window);
            params.setImageHorizontalTranslation(HorizontalTranslation.LEFT);
            params.setImageHorizontalOffset(offset);
            return params;
        }
        int window = width;
        int offset = (int) Math.round(centerY - window / 2.0);
        if (subjectTop != null) {
            // Keep the top of the subject (usually the head) in the frame, with a small margin
            offset = Math.min(offset, (int) Math.round(subjectTop - window * 0.05));
        }
        params.setImageVerticalTranslation(VerticalTranslation.TOP);
        params.setImageVerticalOffset(clamp(offset, 0, height - window));
        return params;
    }

    /**
     * The square of the source photo that the params show, in source pixels (what ImageGeneratorService scales to the canvas).
     */
    public static BufferedImage crop(BufferedImage image, ImageGenParams params) {
        int width = image.getWidth();
        int height = image.getHeight();
        if (width > height) {
            int offset = params.getImageHorizontalOffset() != null ? params.getImageHorizontalOffset() : 0;
            return image.getSubimage(clamp(offset, 0, width - height), 0, height, height);
        }
        if (height > width) {
            int offset = params.getImageVerticalOffset() != null ? params.getImageVerticalOffset() : 0;
            return image.getSubimage(0, clamp(offset, 0, height - width), width, width);
        }
        return image;
    }

    /**
     * Move the window towards the edge that cuts the subject by fraction of the window, kept inside the photo.
     *
     * @return the moved params, or null when the window cannot move that way (wrong axis or already at the edge)
     */
    public static ImageGenParams nudge(int width, int height, ImageGenParams params, CropCheckResponse.CropEdge edge, double fraction) {
        int window = Math.min(width, height);
        int step = (int) Math.round(window * fraction);
        boolean landscape = width > height;
        boolean portrait = height > width;
        int direction;
        if (landscape && edge == CropCheckResponse.CropEdge.LEFT || portrait && edge == CropCheckResponse.CropEdge.TOP) {
            direction = -1;
        } else if (landscape && edge == CropCheckResponse.CropEdge.RIGHT || portrait && edge == CropCheckResponse.CropEdge.BOTTOM) {
            direction = 1;
        } else {
            return null;
        }
        ImageGenParams moved = new ImageGenParams();
        moved.setForceScaleImage(params.getForceScaleImage());
        if (landscape) {
            int current = params.getImageHorizontalOffset() != null ? params.getImageHorizontalOffset() : 0;
            int next = clamp(current + direction * step, 0, width - window);
            if (next == current) {
                return null;
            }
            moved.setImageHorizontalTranslation(HorizontalTranslation.LEFT);
            moved.setImageHorizontalOffset(next);
        } else {
            int current = params.getImageVerticalOffset() != null ? params.getImageVerticalOffset() : 0;
            int next = clamp(current + direction * step, 0, height - window);
            if (next == current) {
                return null;
            }
            moved.setImageVerticalTranslation(VerticalTranslation.TOP);
            moved.setImageVerticalOffset(next);
        }
        return moved;
    }

    static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
