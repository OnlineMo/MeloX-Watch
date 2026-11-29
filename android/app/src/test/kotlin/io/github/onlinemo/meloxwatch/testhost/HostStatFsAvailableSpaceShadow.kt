package io.github.onlinemo.meloxwatch.testhost

import android.os.StatFs
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowStatFs

/**
 * Robolectric 4.16.1 未注册的 StatFs 返回零，不能作为真实启动目录的容量证据。
 * 仅已存在的真实宿主目录在原构造/restat 边界采样可用字节。
 * 未映射的 Android 虚拟系统路径保留原统计；不依赖 Application 启动后的注册。
 * 显式注册的空间（包括零和低空间）保留原 shadow 行为，其余统计 getter 不变。
 */
@Implements(StatFs::class, minSdk = 26)
class HostStatFsAvailableSpaceShadow : ShadowStatFs() {
    private var measuredAvailableBytes: Long? = null

    @Implementation
    protected override fun restat(path: String) {
        super.restat(path)
        measuredAvailableBytes = null
        // 默认单例与显式注册的全零 Stats 身份不同，不能按数值零猜测来源。
        if (selectedStats.get(this) !== defaultStats.get(null)) return
        val hostPath = Path.of(path)
        // 虚拟路径不是宿主目录；缺失备份目录的原默认零值仍由生产预检报 IO。
        if (!Files.isDirectory(hostPath)) return
        measuredAvailableBytes = try {
            val usable = Files.getFileStore(hostPath).usableSpace
            // 沿原 shadow 的字节单位向下取整，保留 Long 且不超报宿主空间。
            val unit = ShadowStatFs.BLOCK_SIZE.toLong()
            usable / unit * unit
        } catch (failure: IOException) {
            // 与平台查询失败的类型一致；保留原失败，不返回人为容量。
            throw IllegalArgumentException(failure)
        }
    }

    @Implementation
    protected override fun getAvailableBytes(): Long = measuredAvailableBytes ?: super.getAvailableBytes()

    companion object {
        // 固定 4.16.1 的已读字段契约；不访问注册表或改写其条目。
        private val selectedStats = ShadowStatFs::class.java.getDeclaredField("stat").apply { isAccessible = true }
        private val defaultStats = ShadowStatFs::class.java.getDeclaredField("DEFAULT_STATS").apply { isAccessible = true }
    }
}
