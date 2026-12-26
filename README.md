# cdp-Infected

codPattern 的感染战附属模组。支持 Minecraft 1.20.1、Forge 47.4.0、Java 17 和 codPattern 0.11.0b 及以上版本。客户端和服务端均需安装。

开局从服务器枪包随机发放主副武器，并在启用 LR Tactical 时发放两件投掷物。正式开战后由 codPattern 显示赛场小地图，感染战本身不标记其他玩家。可搭配 cdp-Killstreak 使用雷达及幸存者空投。

使用 Java 17 和本仓 Wrapper 构建。Windows 执行 gradlew.bat checkInfectedRules build -PcodpatternJar=候选包路径 -PbaselineJar=原始包路径。主包 Manifest、SHA-256、SHA-512 及缓存坐标均依据 gradle.properties。切换构建时同时更新主包提交和摘要，最低依赖保持 [0.11.0b,)。原始版用于独立编译兼容层。runServer 与 runClient 使用 build/infected-qa 下的独立目录，可用 -PdeploymentRunDir 指定空目录。

## 地图与回归

从地图管理入口查看统计、改名、设置结束点或强制结束。扩展主包支持从独立的地图部署入口选择感染战，编辑双方初始点、修改范围、撤销和批量保存。任一阵营缺少安全出生点都不能开始比赛。等待阶段只要还有成员或恢复待办就不能保存。保留原部署仪的 Ctrl＋右键、双角选择、分层和逐点操作，扩展版复用主包提交队列，原始版沿用单图管理锁。旧图的超范围朝向只在编辑视图归一化。小地图不显示其他玩家。

主包 52ce72a 及配套构建对即时持久化的感染地图执行批量只读核验。遇到磁盘定义与运行态冲突时保留文件并报告单图失败。原始主包在批量回调中校验原生字段。遇到外部改图时先备份目录，核对两份定义，再在隔离副本中重启读回。空 NBT 的旧部署仪可持续编辑，换手或修改标签会使旧会话失效。

使用候选主包执行下面的隔离测试。额外传入 -PtestOriginal 时运行原始主包，必须使用不同的空目录。测试玩家使用本机模拟连接，测试类和结构不写入成品。

```powershell
.\gradlew.bat --offline runGameTestServer -PcodpatternJar=候选包路径 -PbaselineJar=原始包路径 -PgameTestRunDir=build/infected-qa/extended
.\gradlew.bat --offline runGameTestServer -PcodpatternJar=候选包路径 -PbaselineJar=原始包路径 -PtestOriginal -PgameTestRunDir=build/infected-qa/original
```
