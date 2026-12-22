package pathwalker.core;

import java.util.Arrays;

/** Minimal long to int hash map without boxing. Missing keys read as -1. */
final class LongIntMap {
    private long[] keys = new long[4096];
    private int[] values = new int[4096];
    private int size;

    LongIntMap() {
        Arrays.fill(values, -1);
    }

    int get(long key) {
        return values[slot(key)];
    }

    void put(long key, int value) {
        int s = slot(key);
        if (values[s] < 0 && ++size * 2 > keys.length) {
            long[] oldKeys = keys;
            int[] oldValues = values;
            keys = new long[oldKeys.length * 2];
            values = new int[keys.length];
            Arrays.fill(values, -1);
            for (int i = 0; i < oldKeys.length; i++) {
                if (oldValues[i] >= 0) {
                    int t = slot(oldKeys[i]);
                    keys[t] = oldKeys[i];
                    values[t] = oldValues[i];
                }
            }
            s = slot(key);
        }
        keys[s] = key;
        values[s] = value;
    }

    private int slot(long key) {
        long h = key * 0x9E3779B97F4A7C15L;
        int s = (int) (h >>> 32) & (keys.length - 1);
        while (values[s] >= 0 && keys[s] != key) {
            s = (s + 1) & (keys.length - 1);
        }
        return s;
    }
}
