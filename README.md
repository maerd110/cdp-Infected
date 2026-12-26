# cdp-Infected

codPattern 的感染战附属模组。支持 Minecraft 1.20.1、Forge 47.4.0、Java 17 和 codPattern 0.11.0b 及以上版本。客户端和服务端均需安装。

开局从服务器枪包随机发放主副武器，并在启用 LR Tactical 时发放两件投掷物。正式开战后由 codPattern 显示赛场小地图，感染战本身不标记其他玩家。可搭配 cdp-Killstreak 使用雷达及幸存者空投。

使用 Java 17 和本仓 Wrapper 构建。Windows 执行 gradlew.bat checkInfectedRules build -PcodpatternJar=候选包路径 -PbaselineJar=原始包路径。主包 Manifest、SHA-256、SHA-512 及缓存坐标均依据 gradle.properties。切换构建时同时更新主包提交和摘要，最低依赖保持 [0.11.0b,)。原始版用于独立编译兼容层。runServer 与 runClient 使用 build/infected-qa 下的独立目录，可用 -PdeploymentRunDir 指定空目录。
