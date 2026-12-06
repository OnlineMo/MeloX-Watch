# 资料库视图退休失败的保留与重试

根据 LP-01/03 的视图生命周期和 LP-11 的写入围栏，取消页面任务不能把 metadata 关闭失败当作已经退休，也不能让关闭异常逸出后台协程。

普通 `closeView` 在原 repository mutex 内释放精确 metadata；若事务失败且该 token 仍属于 live view，只将它加入既有、有配额约束的未退休集合，再传播原异常。下一次 `allocateView` 先真正关闭这些记录，成功后才能创建新 token。metadata 已删后的版本回收失败不重新登记 token。没有增加等待门或隐式重试任务，`RECOVERY_REQUIRED` 仍明确失败；playlist 关闭的原期限、PlainCancel 和保留预览语义继续成立。

`LibraryViewModel` 在 lease 的 `finally` 收集关闭失败，仅向仍显示该精确 page 的状态报告固定 issue，不覆盖已发布的新 view。正常新视图完成后清除该 issue；原取消仍保持取消，未退休记录留在 repository 中供下一次明确打开重试。

原 `LibraryStartupRetryTest` 的 owner teardown 等待实际 `leaseJob` 退出后才关闭 backup owner。已有首扫失败与普通刷新案例增加真实 Room、真实 backup 排他、取消关闭及下次明确打开重试的核验。页面发布后的短事务仍可能占用 writer，排他 fixture 仅在尚未进入时重试真实 `BUSY`，使用单调 10 秒入场期限和可取消让出；进入后不再套入场期限或重试异常，实际 owner 的结果仍被等待。原 SDK、断言和 30 秒案例期限保留；没有增加测试定义或替换歌词案例。

PR #93 的首次运行 `47554424508/1` 绑定 source `381b8e90433f293d8dfc6063a35a4228a0421aa2`、build `322dc5d9f9d28d6d45d4e581bceadf4dbf74dcf9`。原报告有手表 3558 项中的 1 项失败及手机 157 项通过；完整日志的异常源是 `LibraryStartupRetryTest.aRealFirstFailureCanRetryIntoRoomAndANormalRefreshKeepsItsObservers` 的 lease teardown。其 `LibraryException(STORAGE_UNAVAILABLE)` 由 `SQLiteDatabaseLockedException("Backup operation owns storage")` 导致，属于 backup 写入围栏的明确准入拒绝，不据此判定原生 SQLite 物理锁故障。后续 `OnlineLyricsEntryViewModelTest.constructionHiddenAndOptionsDoNotAuthorizeNewLyricsAndHiddenSamplingStops` 在进入时以 `UncaughtExceptionsBeforeTest` 接收此前逸出的异常。

PR #93 后继将上述资料库退休根因修复纳入显式开发诊断的同一提案。原三个诊断代码文件保持既有行为，仅扩展现有资料库启动案例并补全 owner 清理；测试文件字节改变，原测试定义数量、SDK 和期限保持，歌词案例未修改。

后继 run `47566791075/1` 绑定 source `c80ae360b1ea878baca95471d8c5f7551262a2c9`、build `03ae7a85b58773994c90f7c2f20fab4fd2428f8c`，原 3715 项中仅扩展的资料库启动案例失败。实际取消关闭后的 `STORAGE_UNAVAILABLE` 及旧视图仍存在的断言已执行。根据高层准入契约，再次进入页面先检查 `requireBackupStorageReady`；排他仍持有时以 `BUSY` 拒绝，尚未进行新视图分配。回归错误等待低层 `STORAGE_UNAVAILABLE` 而耗尽原 10 秒等待期限，现按高层准入断言 `BUSY`；仍核对未新增视图、释放排他后明确重载及旧视图真正删除。原报告 artifact `15952752526` 的 ZIP SHA-256 为 `93050f82715f1ba270f1b078334bc35a922a70955ee475974df7e50d6d0d10c5`，保留失败结果，生产实现及原案例期限不变。

后继源码与回归定义尚待云端执行和精确 APK 验证；不补记旧 source 成功、原 AC 或候选发布通过。
