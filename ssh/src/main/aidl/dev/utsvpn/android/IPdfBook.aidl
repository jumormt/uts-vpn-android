package dev.utsvpn.android;
import android.os.ParcelFileDescriptor;
import android.graphics.Bitmap;

interface IPdfBook {
    int open(in ParcelFileDescriptor source);
    Bitmap page(int index);
}
