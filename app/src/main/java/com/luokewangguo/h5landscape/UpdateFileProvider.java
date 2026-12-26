package com.luokewangguo.h5landscape;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * 只读 ContentProvider，把下载到应用私有目录的更新 APK 临时授权给系统安装程序。
 * 不导出、不参与备份，授权通过 Intent.FLAG_GRANT_READ_URI_PERMISSION 完成。
 */
public final class UpdateFileProvider extends ContentProvider {

    private static final String AUTHORITY_SUFFIX = ".updatefiles";
    private static final String APK_NAME = "update.apk";
    private static final String MIME_APK = "application/vnd.android.package-archive";

    public static File getApkFile(Context context) {
        return new File(new File(context.getFilesDir(), "updates"), APK_NAME);
    }

    public static Uri getApkUri(Context context) {
        return new Uri.Builder()
                .scheme("content")
                .authority(context.getPackageName() + AUTHORITY_SUFFIX)
                .appendPath(APK_NAME)
                .build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs,
                        String sortOrder) {
        String[] columns = projection != null
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        Context context = getContext();
        if (context == null || !isExpectedUri(uri)) {
            return cursor;
        }
        File file = getApkFile(context);
        if (!file.exists()) {
            return cursor;
        }
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) {
                row[i] = "RocoKingdom-Landscape-update.apk";
            } else if (OpenableColumns.SIZE.equals(columns[i])) {
                row[i] = file.length();
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return isExpectedUri(uri) ? MIME_APK : null;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) {
            throw new SecurityException("UpdateFileProvider is read-only");
        }
        Context context = getContext();
        if (context == null || !isExpectedUri(uri)) {
            throw new FileNotFoundException("Unknown update file: " + uri);
        }
        File file = getApkFile(context);
        if (!file.exists()) {
            throw new FileNotFoundException("Update file does not exist");
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    private boolean isExpectedUri(Uri uri) {
        return uri != null && APK_NAME.equals(uri.getLastPathSegment());
    }
}
