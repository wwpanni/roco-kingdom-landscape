package com.luokewangguo.h5landscape;

/**
 * 从 update.json 解析出的更新信息。
 */
public final class UpdateInfo {
    public final int versionCode;
    public final String versionName;
    public final String apkName;
    public final String sha256;
    public final long size;
    public final String notes;
    public final UpdateSource source;

    public UpdateInfo(int versionCode, String versionName, String apkName, String sha256,
                      long size, String notes, UpdateSource source) {
        this.versionCode = versionCode;
        this.versionName = versionName;
        this.apkName = apkName;
        this.sha256 = sha256;
        this.size = size;
        this.notes = notes;
        this.source = source;
    }
}
