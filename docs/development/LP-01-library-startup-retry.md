# LP-01 资料库的明确初始化重试

根据 F-001/F-003 的离线访问与播放准备，以及 LP-11 的恢复屏障和实际物理退出契约，资料库在初始化失败后提供明确重试。原入口只重新打开查询视图，未重新初始化共享存储；现在初始化成功前禁止视图准入，重新加载通过同一 Application、启动 Deferred 和 BackupCoordinator 重新检查存储。

八秒期限只约束被动等待原观察任务、原启动 Deferred 和共享物理通道实际退出。原任务的取消或异常继续传播，实际恢复不受这个新期限截断；失败仍区分 BUSY、STORAGE_FULL、RECOVERY_REQUIRED 和普通存储不可用，不清数据库或重播恢复操作。正常初始化完成后的刷新沿原视图路径执行，不重新订阅共同观察者。

页面停止后保留仍未退出的原观察任务。后继等待者被取消或等待超时，不替换仍持有实际读取或子任务的原 owner；再次进入和明确重试仍等待这个精确 owner。存储成功前的导航、搜索与筛选不越过视图准入。

新增七个回归定义使用真实 Application、共享存储及 native Room，覆盖一次系统调用失败后的成功重试、原初始化尚未退出、忽略取消的物理读取、被动等待超时、原 Deferred 取消、空间失败分类，以及多次可见性变化后的精确退休。[PR #53/run46203771820/1](https://github.com/OnlineMo/MeloX-Watch/actions/runs/46203771820)在JUnit初始化时拒绝其中返回页面状态的表达式体方法，报`InvalidTestClassError`；该轮七个业务方法均未执行。明确标注`Unit`后的[run46211755021/1](https://github.com/OnlineMo/MeloX-Watch/actions/runs/46211755021)实际执行全部七个方法，六个成功，仅空间错误分类失败。这是重试入口修复；当前资料库失败的底层原因仍待真实异常类型与调用证据，AC-003-N/E 和全部首版门槛保持待验收。

空间失败用例原先向系统调用故障门抛出业务 `BackupException`；它继承 `IOException`，固定主机 POSIX 桥按其合同转换成 `EIO`，实际输入已经不是空间耗尽。后继改用真实 `ENOSPC` 输入；共享 coordinator 在原领域异常优先规则后，把直接到达的 `ENOSPC/EDQUOT` 转为 `STORAGE_FULL`，其他 errno 保持普通 IO。预检后的真实写入也可能耗尽空间，因此分类不能只依赖容量预检。原七个方法、断言、SDK、期限和物理退休边界保持，桥接规则不改；这两路径窄修已独立静审，完整新云验及新 APK 实测待取得。

同批修复 LP-11 的平台容量查询。固定 Android 32 对应的 [libcore源码](https://android.googlesource.com/platform/libcore/+/7703bd780d49a24057487a9e89a2905ea26b7ff6/ojluni/src/main/java/sun/nio/fs/UnixFileSystemProvider.java)中，`Files.getFileStore` 经 provider 无条件抛出 `SecurityException`；合法私有目录也会被拒绝。中间的`File.usableSpace`路径通过完整单元回归，但触发`UsableSpace`的缓存分配建议。当前采用SDK26/32公开的`StatFs.availableBytes`，对应普通进程可用块`f_bavail * f_frsize`，保守观察当前字节。查询错误或零值仍为IO，512MiB预留、Long减法、空间不足分类、私有目录身份和实际写入失败路径保持。此修复依据平台契约，不追认旧APK的实际异常类型；新APK的恢复和播放仍须实测。

固定Robolectric4.16.1的未注册StatFs默认值为零。新增Test-only全局桥在原构造/restat边界测量真实host FileStore的可用字节，按原4096字节单位向下取整并保留Long；通过默认单例身份区分未注册与显式注册值。显式零/低空间和其余统计getter沿原shadow，空间不足或查询失败不填人为容量。三路径完整前后像独审通过，收据`d5a5bef613f7810bd7e5142673a3adb0b249938c13516b359a32d49303029218`；应用与测试桥已接入，完整新云验待执行。

BackupCoordinator 的私有失败槽仅在 Debug 内存保留一个原错及固定框架调用点，用于必要时的本地定位。实际获准重试、Ready、取消及 owner 关闭时清空；无锁 Ready 快返回不清另一轮的诊断，`withContext` 返回调度中的取消也在原锁内清空。没有新任务、恢复动作或日志输出。只读工具限于固定异常类别、调用点和确实存在的 errno，原消息、原栈、业务及配置值不进入报告或云端。

诊断最多检查八个 cause、六十四个 frame，只保存固定调用点整数；原 Throwable 图和一次惰性构建的完整栈数组没有字节上限，风险仅限 Debug，不能据对象数量或检查上限声称内存达标。发行包禁用捕获；完整发行性能仍依14独立验收。
