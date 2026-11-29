# LP-14 独立视图退休收据

根据 LP-13/14 的授权、取消与物理完成契约，独立视图关闭先保留原 Deferred，
再判断活动 peer、授权或剩余 wire。实际 Room 删除及 peer 清空不表示 coroutine
及其结构化子任务已经完成；待定收据始终复用，普通停止保留已完成的失败。

一份有界 `viewRetirementPeer` 与 Deferred 在原服务器锁内同时绑定，session 固定
来自该 Resources 的 opening。明确恢复按原收据的 peer/session 重新关闭，即使
活动 peer 已清空；缺少原身份时返回原失败。旧成功只在活动 peer 为空时复用，
新逻辑所有者即使具有相同 fingerprint 也不能沿用旧成功。

新增两个实际手机 Client、TLS Server 与 native Room 回归定义。先主动断开 wire，
确认零连接但保留原授权目录视图；撤权后的真实 closePeerViews 删除该视图，再
由继承原 worker Job 的单个有界 child 固定 body 已返回、Deferred 未完成的窗口。
测试只在原锁内读取资源与收据，不注入 peer、Deferred 或成功结果。停止需保持
CLOSING；取消等待不取消原 worker，释放 gate 后要求实际零视图和 OFF。

失败变体在实际删除与 peer 清空后令该 child 失败，普通停止保留原失败，明确
恢复产生一份新尝试并再次执行同 peer/session 的真实幂等关闭。先后两份失败
收据保持失败。两个 gate 均有五秒期限，失败收尾先释放 gate、恢复实际 server，
再关闭 Room；没有增加九秒 idle sleep。授权、live-wire 分工、viewsRetired 判定、
连接/视图限额、关闭线程及现有异常断言保持。

成功旧收据与新逻辑所有者的分支已有源码保护。当前 opening 撤权后一次性码被
清除，没有重新配对的正常准入，因此本批不伪造该状态的双端正常测试。此保护
只有静态审阅；两个新增回归尚未执行。原云端错误仅映射源码行且缺少实际 cause，
本次静态发现不追认为该失败的根因。云编译/测试/lint、精确双 APK、设备、声音、
性能及原 AC 继续单独待验，本文不完成128项范围、256项验收或发布批准。
