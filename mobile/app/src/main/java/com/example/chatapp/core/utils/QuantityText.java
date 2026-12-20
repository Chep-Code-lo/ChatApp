package com.example.chatapp.core.utils;

import android.content.res.Resources;
import androidx.annotation.PluralsRes;

/** Keep the full count for display even when the selection API requires an int. */
public final class QuantityText {
    private QuantityText() {}

    public static String format(Resources resources, @PluralsRes int id, long count) {
        return resources.getQuantityString(id, (int) Math.min(count, Integer.MAX_VALUE), count);
    }
}
