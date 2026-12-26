package dev.saveswap.app.access;

// File work as the shell user (uid 2000), bound through Shizuku. Paths are relative to
// /storage/emulated/0 and validated as RelPath in the service. Failures arrive as
// IllegalStateException with a message (the only exception types binder carries are fixed).
interface IFileService {
    // Shizuku calls this transaction code to stop a user service.
    void destroy() = 16777114;

    // Entry as "<d|f><l|->\0<size>\0<lastModified>\0<name>", or null when missing.
    String stat(String path) = 1;
    String[] list(String path) = 2;
    ParcelFileDescriptor openRead(String path) = 3;
    ParcelFileDescriptor openWrite(String path) = 4;
    void mkdirs(String path) = 5;
    void delete(String path) = 6;
    boolean isRunning(String packageName) = 7;
    void forceStop(String packageName) = 8;
}
