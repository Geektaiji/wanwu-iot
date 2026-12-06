package com.geektaiji.c3hub;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * 极简 FileProvider（不引 AndroidX）：把 App 私有目录里的 APK 以 content:// 暴露给系统安装器。
 * 仅本应用使用，grantUriPermissions 打开，下载完成时用 FLAG_GRANT_READ_URI_PERMISSION 授权。
 */
public class ApkProvider extends ContentProvider {

    static final String AUTHORITY = "com.geektaiji.c3hub.apk";

    /** 下载目录：外部私有目录，免存储权限 */
    static File dir(android.content.Context ctx) {
        File d = new File(ctx.getExternalFilesDir(null), "apk");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private File fileOf(Uri uri) {
        return new File(dir(getContext()), uri.getLastPathSegment());
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        return ParcelFileDescriptor.open(fileOf(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        File f = fileOf(uri);
        MatrixCursor c = new MatrixCursor(
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        c.addRow(new Object[]{uri.getLastPathSegment(), f.length()});
        return c;
    }

    @Override
    public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
