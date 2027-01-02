# cdp-Infected 1.0.8

感染战附属，需双端安装。目标环境为 Minecraft 1.20.1、Forge 47.4.0、Java 17、TaCZ 和 COD Pattern 1.0.1。依赖范围为 `[1.0.1,)`，本次验证的主包修订为 87b2351，包含 Modern UI 表情字体并发修复。主包 SHA-256 为 `8f9c0241e977177208a673b7aefb7e235c3bc2a76683e1df75e63285cef85038`。升级前在原版本完成未决的地图事务，正常停服，备份完整世界、配置和模组，客户端和服务端一起更新。回退请整体恢复同一时间点的备份。

开局从服务器枪包随机发放主副武器。可用的 LR Tactical 投掷物池非空时发放两件投掷物。12 秒后揭晓首名感染者，正式比赛 150 秒，前五次转化各增加 30 秒，感染者复活用时 3 秒。单装时只向主包小地图提供赛场区域。搭配 cdp-Killstreak 可使用雷达和幸存者空投。房间类型仍为 `infected`，阵营键仍为 `survivors`、`infected`。

## 地图部署

管理员可以在按键设置中绑定「打开地图部署」，也可以右键使用主手或副手的主包地图部署仪 `codpattern:map_deployment_tool`。两种方式均由主包核验权限并打开统一工作台。

1. 选择「感染战」新建地图，选取两个角后创建。已有地图可以从目录进入并调整边界。
2. 在阵营出生点图层选择幸存者或感染者，预览、增删、移动点位或调整朝向。
3. 编辑草稿时可撤销。批量保存后等服务器确认，再重新读取。修订过期时，先重新加载并核对改动。
4. 统计、改名、设置结束点与强制结束在主包「地图管理」中操作。

**从 1.0.7 及更早版本升级**　感染战独立部署工具已移除。已有存档中的该物品及其标签在加载时失效，既不转换为主包部署仪，也不会自动提交旧选区。请在备份副本中先核对背包、容器、掉落物及地图。旧版本的快捷操作不再生效。

原生定义仍保存在世界的 `serverconfig/codpattern/maps/infected`。旧图超界角度仅在编辑视图中归一化，未编辑的点与扩展字段会随保存保留。空阵营可保存草稿。两方均有安全出生点才能开局。等待阶段已有成员或有恢复待办时不能编辑。自动保存与停服时对即时持久化的图只做核验。如发现磁盘冲突，停写后保留双方定义和完整备份，在隔离副本中核对。

## 构建和回归

在本仓使用 JDK 17 与 Gradle Wrapper。主包须为同时包含双清单和嵌套依赖的正式分发。更换构建时同步核对 `gradle.properties` 中的版本、提交、SHA-256 和 SHA-512。缓存坐标包含 SHA-256。历史 `baselineJar` 与 `testOriginal` 对照仅适用于独立的 1.0.6 源码及相应旧宿主，禁止混入新版验收。

```powershell
$hostRoot = (Resolve-Path '../../codPattern').Path
$bundle = Join-Path $hostRoot 'build/emoji-thread-0102c/bundle01'
$hostArgs = @('--offline', '--max-workers=2', '-I', "$hostRoot/tools/addon-host.gradle",
    "-PcdpBundle=$bundle", "-PcodpatternJar=$bundle/codpattern-1.0.1.jar")
.\gradlew.bat @hostArgs checkInfectedRules build
$dir = 'build/infected-qa/' + [guid]::NewGuid().ToString('N')
.\gradlew.bat @hostArgs runGameTestServer "-PgameTestRunDir=$dir"
$dir = 'build/infected-qa/' + [guid]::NewGuid().ToString('N')
.\gradlew.bat @hostArgs runGameTestServer "-PgameTestRunDir=$dir" -PwithLrTactical=true
```

`checkInfectedRules` 同时运行规则与小地图断言。GameTest 的部署客户端夹具来自 COD Pattern 1.0.1，在本机模拟 Forge 连接，校验真实服务端会话、射线取点、排队、落盘和回执。发行包排除测试类和结构。真实双端验收仍需独立运行。开发端启动用 `-PdeploymentRunDir` 指定独立空目录。
