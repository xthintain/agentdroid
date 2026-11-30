package com.termux.terminal;

/**
 * Native JNI bridge to upstream termux/termux-app PTY engine (libtermux.so).
 */
public final class JNI {
    public static final boolean NATIVE_LOADED;

    static {
        boolean ok = false;
        try {
            System.loadLibrary("termux");
            ok = true;
        } catch (Throwable ignored) {
            ok = false;
        }
        NATIVE_LOADED = ok;
    }

    public static native int createSubprocess(
        String cmd,
        String cwd,
        String[] args,
        String[] envVars,
        int[] processId,
        int rows,
        int columns,
        int cellWidth,
        int cellHeight
    );

    public static native void setPtyWindowSize(int fd, int rows, int cols, int cellWidth, int cellHeight);

    public static native void setPtyUTF8Mode(int fd);

    public static native int waitFor(int processId);

    public static native void close(int fileDescriptor);
}
