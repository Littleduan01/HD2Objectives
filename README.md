# HD2Objectives

**MyHD2 任务目标模组（Minecraft 1.21.1 / NeoForge 21.1.249）**

提供终端上传、雷达校准、虫巢爆破、支线设施与目标守卫波次等完整任务目标框架。

> 普通玩家或服主无需手动编译本仓库，请直接前往主发布仓库 [`Littleduan01/MyHD2`](https://github.com/Littleduan01/MyHD2) 使用一键安装脚本或 CLI 工具完成部署。

## 运行环境与版本基线

- Minecraft: `1.21.1`
- NeoForge: `21.1.249` / Youer `1.21.1` / Velocity `3.5.1`
- Java: `21`

## 开发者构建指南

```powershell
./gradlew clean build -Ptacz_jar_path=<path-to-tacz.jar> -Pgeckolib_jar_path=<path-to-geckolib.jar> -Phd2core_jar_dir=<dir> -Phd2weapons_jar_dir=<dir> -Phd2enemies_jar_dir=<dir>
```

## 许可协议与致谢

- 代码协议：**MIT**（详见 [`LICENSE`](LICENSE)）
- 第三方创作者与开源组件声明见 [`CREDITS.md`](CREDITS.md)。
