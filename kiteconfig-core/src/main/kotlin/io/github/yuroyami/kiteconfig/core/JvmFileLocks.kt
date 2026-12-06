package io.github.yuroyami.kiteconfig.core

import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

/**
 * One in-JVM lock per lock file, shared by every thread of the Gradle daemon.
 *
 * A file lock belongs to the whole JVM. A second thread that asks for it gets
 * `OverlappingFileLockException` instead of waiting. Threads queue here first,
 * so only one of them asks for the file lock.
 */
internal object JvmFileLocks {
    private val locks = ConcurrentHashMap<Path, ReentrantLock>()

    /** Runs [block] while holding the JVM lock of [lockFile]. The parent folder must exist. */
    fun <T> withLock(lockFile: Path, block: () -> T): T {
        // The real parent path is the key, so two spellings of one folder share a lock.
        val parent = lockFile.toAbsolutePath().normalize().parent
        val key = (parent?.toRealPath() ?: lockFile.toAbsolutePath()).resolve(lockFile.fileName.toString())
        val lock = locks.computeIfAbsent(key) { ReentrantLock() }
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}
