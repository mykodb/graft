# 脚本侧 API 回归（tools/apiprobe）

不启动游戏，把 `LuaSystemApi` 装进一个裸 LuaJ 环境，用假的设备视图跑一遍
`sys.wireless.*` 之类容易写错返回形状/权限判定的接口。

```bash
./gradlew --offline apiprobe    # 环境（classpath/JVM/MC 版本）由 build.gradle.kts 决定
tools/apiprobe/run.sh           # 等价于上面的薄包装
```

| 检查 | 期望 |
|:--|:--|
| `find` / `list` / `device` | 返回表的形状对（id/type、下标从 1 开始） |
| 未批准 | `nil, "not connected"` |
| 没网卡 | `nil, "no net"` |
| 写允许 / 写关闭 | `true` / `false, "no permission"` |
| 读关闭 | 句柄能拿到，`state()` 是 nil |
| 存储关闭 | 硬盘库 `get()` 返回 `nil, "no permission"` |
| 远端视图 | 没有 `requests/approve/deny/kick`、没有中继器的 `list/device`（防链式跳网） |

改 `LuaSystemApi` / 无线权限时先跑一遍。
