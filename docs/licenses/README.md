# 许可证原文（中文导读）

本目录放的是第三方组件的许可证**原文**。按许可要求，原文必须与官方发布的一致，所以
`Apache-2.0.txt`、`BouncyCastle.txt` 保留英文，不做翻译或改写。

下面是要点的中文说明，只帮助理解；如与英文原文有歧义，以原文为准。

## Apache-2.0.txt —— Apache 许可证 2.0 版（2004 年 1 月）

适用组件：Kotlin 标准库、kotlinx.serialization、AndroidX 与 Jetpack Compose、ZXing core、
Gradle 与 Android Gradle 插件、Animal Sniffer、安卓 API 签名，以及从 OpenHarmony
`security_device_auth` 移植到 `core/auth` 的那部分代码。

要点：

- 可以商用、修改、再分发，也可以闭源分发衍生作品。
- 再分发时要保留版权声明、许可证全文，并附上你做的修改说明；原作品带 `NOTICE` 文件时一并保留。
- 不得用原作者的名字或商标为自己的衍生品背书。
- 软件按「现状」提供，不附带任何明示或默示担保；作者不对使用造成的损失负责。
- 如果因专利问题起诉他人（或主张专利），本许可证授予你的专利授权随之终止。

## BouncyCastle.txt —— Bouncy Castle 许可（MIT 风格）

适用组件：`bcprov-jdk18on`。本项目只用它的轻量级 API 做 X25519 密钥交换和 Ed25519 签名，
不使用 JCE Provider。

要点：

- 允许使用、复制、修改、合并、发布、再许可和销售，商用也可以。
- 在所有副本或主要部分里保留版权声明和这段许可声明。
- 软件按「现状」提供，不附带担保；作者不对使用造成的损失负责。

## 新增依赖时

1. 把许可证原文放进本目录（文件名用组件或许可证名）。
2. 在 [../THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md) 的表格里登记组件、作者和许可。
3. 如果许可证要求附带 `NOTICE`，把 `NOTICE` 也放进本目录。