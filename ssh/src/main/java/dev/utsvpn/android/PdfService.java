package dev.utsvpn.android;

import android.app.Service;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import java.io.IOException;

/** Each viewer binds a separate isolated instance. Only the read-only document FD crosses in. */
public final class PdfService extends Service {
    private PdfRenderer document;
    private final IPdfBook.Stub binder = new IPdfBook.Stub() {
        @Override public int open(ParcelFileDescriptor source) {
            synchronized (this) {
                try {
                    document = new PdfRenderer(source);
                    return document.getPageCount();
                } catch (IOException | RuntimeException e) {
                    try { source.close(); } catch (IOException ignored) {}
                    return e instanceof SecurityException ? -1 : 0;
                }
            }
        }

        @Override public Bitmap page(int index) {
            synchronized (this) {
                if (document == null || index < 0 || index >= document.getPageCount()) return null;
                try (PdfRenderer.Page page = document.openPage(index)) {
                    int w = page.getWidth(), h = page.getHeight();
                    if (w <= 0 || h <= 0) return null;
                    double ratio = Math.min(3200.0 / Math.max(w, h), Math.sqrt(4800000.0 / w / h));
                    Bitmap image = Bitmap.createBitmap(Math.max(1, (int) (w * ratio)),
                            Math.max(1, (int) (h * ratio)), Bitmap.Config.ARGB_8888);
                    image.eraseColor(Color.WHITE);
                    page.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    return image;
                } catch (RuntimeException e) { return null; }
            }
        }
    };

    @Override public IBinder onBind(Intent intent) { return binder; }
    @Override public void onDestroy() {
        synchronized (binder) {
            if (document != null) document.close();
            document = null;
        }
        super.onDestroy();
    }
}
