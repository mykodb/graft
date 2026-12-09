# Graft

一个还在早期的设施自动化模组：编写 Lua 脚本和一系列设备。

> 1.0.0-α · Minecraft 26.1.2 · NeoForge 26.1.2 · KotlinForForge

> 说明：这个模组用 AI 辅助开发——设计、写码、修 bug 有相当一部分是跟 AI 打出来的，不是纯手写。代码里可能带着这类协作的痕迹，介意的话留意一下，也欢迎在 issue 里讨论。

## 现在能玩什么

还在一期搭建，能跑通的是最薄的一条线：

- RT + 能量线缆 + 计算机供电
- 使用螺丝刀装配拼装计算机
- 计算机里跑 gsh（一个 Lua shell），`help` 看命令，`ls`/`cd`/`cat` 读盘，脚本使用`edit`编写在硬盘上运行
- 接一盏灯，写脚本让它随传感器开合——"抄示例 + 改数字"就能让一个设施活起来

```bash
./gradlew build
```

## 仓库结构

- `src/`：graft 本体（Lua 计算机、设备、线缆、无线……）
- `gterm/`：独立的终端模组 **GTerm**（VT 内核 + 终端界面 + 最小终端方块），既可以单独装，也可以被别的模组用 jarJar 内嵌；graft 自己就把它嵌在 jar 里，玩家不用另装。用法见 [GTerm 仓库](https://github.com/mykodb/gterm)。

## 协议

[MIT](LICENSE)