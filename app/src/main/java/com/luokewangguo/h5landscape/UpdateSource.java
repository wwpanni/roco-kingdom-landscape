package com.luokewangguo.h5landscape;

/**
 * 应用内更新可选的下载来源。
 */
public enum UpdateSource {
    AUTO("auto", R.string.update_source_auto),
    GITHUB("github", R.string.update_source_github),
    MIRROR("mirror", R.string.update_source_mirror);

    public final String preferenceValue;
    public final int labelResId;

    UpdateSource(String preferenceValue, int labelResId) {
        this.preferenceValue = preferenceValue;
        this.labelResId = labelResId;
    }

    public static UpdateSource fromPreference(String value) {
        if (value != null) {
            for (UpdateSource source : values()) {
                if (source.preferenceValue.equals(value)) {
                    return source;
                }
            }
        }
        return MIRROR;
    }
}
