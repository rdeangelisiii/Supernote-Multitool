package com.sntoolbar;

import android.graphics.Bitmap;
import android.graphics.ImageDecoder;

import java.io.File;

/**
 * Android's fast picture reader, which only Android 9 and later have. In a class of its own, and used only there: a class that so
 * much as names it in a method can't be loaded on Android 8.1 (A5 X, A6 X). ToolbarModule did, and nothing of the plugin worked.
 */
final class PictureDecoder {
    private PictureDecoder() {}

    static Bitmap decode(String src, double maxW, double maxH) throws java.io.IOException {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(new File(src)), (decoder, info, s) -> {
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            int w = info.getSize().getWidth(), h = info.getSize().getHeight();
            float k = Math.min(1f, Math.min((float) maxW / w, (float) maxH / h));
            if (k < 1f) decoder.setTargetSize(Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)));
        });
    }
}
