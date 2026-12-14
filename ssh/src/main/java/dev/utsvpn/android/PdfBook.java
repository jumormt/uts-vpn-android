package dev.utsvpn.android;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfDocument;
import java.io.FileOutputStream;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** The SFTP worker loads the book once. Subsequent page changes use local Binder calls. */
final class PdfBook implements ServiceConnection, AutoCloseable {
    private static final AtomicInteger serial = new AtomicInteger();
    private final Context context;
    private final CompletableFuture<IPdfBook> ready = new CompletableFuture<>();
    private IPdfBook renderer;
    private boolean bound;
    private int count;

    PdfBook(Context context) { this.context = context.getApplicationContext(); }

    // Check the isolated service and both page renders once per OS version using only generated data.
    static boolean check(Context context) {
        File temp = null;
        try (PdfBook book = new PdfBook(context)) {
            temp = File.createTempFile("uts-check-", ".pdf", context.getCacheDir());
            PdfDocument test = new PdfDocument();
            try (FileOutputStream out = new FileOutputStream(temp)) {
                for (int page = 1; page <= 2; page++) {
                    var surface = test.startPage(new PdfDocument.PageInfo.Builder(200, 300, page).create());
                    surface.getCanvas().drawColor(page == 1 ? Color.BLACK : Color.WHITE);
                    test.finishPage(surface);
                }
                test.writeTo(out);
            } finally {
                test.close();
            }
            Bitmap first = book.open(temp);
            if (book.count() != 2 || Color.red(first.getPixel(100, 100)) > 10) return false;
            Bitmap second = book.page(1);
            return second != null && Color.red(second.getPixel(100, 100)) > 245;
        } catch (Exception | LinkageError e) {
            return false;
        } finally {
            if (temp != null && !temp.delete()) temp.deleteOnExit();
        }
    }

    int count() { return count; }

    Bitmap open(File file) throws Exception {
        bound = context.bindIsolatedService(new Intent(context, PdfService.class),
                Context.BIND_AUTO_CREATE, "pdf" + serial.incrementAndGet(), context.getMainExecutor(), this);
        if (!bound) throw new IOException();
        renderer = ready.get(12, TimeUnit.SECONDS);
        try (ParcelFileDescriptor source = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)) {
            count = renderer.open(source);
        }
        if (count < 0) throw new SecurityException();
        if (count == 0) throw new IOException();
        Bitmap first = page(0);
        if (first == null) throw new IOException();
        return first;
    }

    Bitmap page(int index) {
        try { return renderer.page(index); }
        catch (RemoteException | RuntimeException e) { return null; }
    }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        ready.complete(IPdfBook.Stub.asInterface(binder));
    }
    @Override public void onServiceDisconnected(ComponentName name) {
        ready.completeExceptionally(new IOException());
    }
    @Override public void onNullBinding(ComponentName name) { onServiceDisconnected(name); }
    @Override public void onBindingDied(ComponentName name) { onServiceDisconnected(name); }

    @Override public void close() {
        if (bound) context.unbindService(this);
        bound = false;
    }
}
