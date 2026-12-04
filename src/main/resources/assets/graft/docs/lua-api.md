# Lua API 参考

> 同一份文档也打包在 `assets/graft/docs/lua-api.md`（游戏内 F10 可看），改动时两边同步。


计算机里脚本能用的全部接口。

**缺失能力时静默执行，但返回原因**：调用不会报错，返回值里带失败原因，
脚本想检查就自己判断、自己打印。

```lua
local ok, why = sys.sound.tone(440)
-- ok=false, why="no audio"

local d, why = sys.device.get("lamp@1")
-- d=nil, why="no net"
```

| 缺少的能力 | 返回值 |
|:--|:--|
| `audio` | `false, "no audio"` |
| `terminal` | `false, "no terminal"` |
| `drive` | `false, "no drive"`；读/列表给空值 |
| `net` | `false/{} /nil, "no net"` |

不检查返回值也照常运行——这是“通用的脚本跑在通用机器上”的前提。

**属性检测只认 `sys.has(...)` / `sys.caps()`。** 不要用 `if sys.xxx then` 探测能力——
程序在**加载期**会被扫一遍接口清单，引用了不存在的接口（删掉/改名的）会直接失败：

```
unknown api: sys.device.foo (main.lua)
```

字符串和注释里的内容不算引用。这条检查只覆盖"名字不存在"，**发现不了"名字没变但返回结构变了"**——
那种情况只能靠文档和你自己的测试。

```lua
-- sys 是全局表，直接用
sys.device.list()
sys.power.energy()
```

---

## 全局函数

| 函数 | 说明 |
|:--|:--|
| `print(...)` | 输出到终端 |
| `clock()` | 开机以来的**秒数**（浮点） |
| `sleep(秒)` | 让出 n 秒 |
| `tick(n)` | 让出 n 个服务器 tick（精确版） |
| `exit()` | 结束当前程序（之后会带退出码） |
| **`run(文件)`** | **启动一个程序**，返回 `(退出码, 错误)`：`0` = 正常 |
| **`dofile(文件)`** | **在当前环境里执行**（配置 / 装库）；原生语义：失败直接抛错，用 `pcall` 接 |
| `require("名字")` | 加载模块并缓存，返回模块值 |

三个"拿代码来用"的名字分工：

| 名字 | 拿回来什么 | 有没有缓存 | 在哪个环境跑 |
|:--|:--|:--|:--|
| `require` | 模块返回的表/值 | 有（`package.loaded`） | 当前程序 |
| `dofile` | 这段代码的返回值，定义的变量留在这儿 | 无 | **当前环境** |
| `run` | 一个子程序的退出码 | — | 新程序（有自己的作用域） |

```lua
dofile("/lib/util.lua")          -- 装库：函数直接可用
local ok, err = pcall(dofile, "/cfg.lua")   -- 配置：失败了也不炸

local code, err = run("/main.lua")
if code ~= 0 then print("failed: " .. tostring(err)) end
```

```lua
print("hi", 1, true)
sleep(0.05)          -- 约 1 tick
tick(20)             -- 精确 20 tick
```

---

## 文件：`fs`

```lua
fs.list("/")             -- 目录项（文件 / 子目录带 /）
fs.list("/mnt/bank")     -- 指定目录
fs.read("a.lua")         -- 内容，没有返回 nil
local ok, err = fs.write("a.lua", code)   -- 失败返回原因
fs.usage()               -- { files, used, capacity }，没盘返回 nil
fs.mount(handle, "/mnt/x")   -- 挂载网络盘（需要 net 能力 + 设备够得着）
fs.umount("/mnt/x")
```

`fs.write` 失败原因：`no drive` / `bad path` / `disk full` / `too many files`。

`fs.mount` 失败原因：`no net`（没网卡）/ `not reachable`（不在你的网络上）/ `not found` / `no permission`（归属）/ `bad handle` / `bad path` / `already mounted`。

> 本地盘（插在机箱里的）不需要 net：`fs.list / read / write / usage` 照常用。
> 只有**通过网络访问的东西**才要网卡：`sys.device.*`、`sys.wireless.*`、`fs.mount` 的网络盘。
> 物理交互（螺丝刀开配置界面）不需要网卡。

---

## 终端：`term`

```lua
term.write(text)         -- 写原始字节（支持 ANSI 转义）
term.clear()             -- 清屏
term.setCursor(col, row) -- 1 起
term.size()              -- { width, height }
term.mouse(true)         -- 开/关鼠标上报（SGR）
```

---

## 设备：`sys.device`

```lua
sys.device.list()        -- 网络上的设备（需要 net 能力）
sys.device.get("lamp@k3f9x2qm1abc")
sys.device.all("lamp")   -- 同类型全部
sys.device.categories()  -- {"lamp","battery",...}
```

设备句柄：

```lua
d.id        -- "lamp@k3f9x2qm1abc"
d.type      -- "lamp"
d.state()   -- 只读状态表
d.set(k, v) -- 写入；成功 true，无权限返回 false, "no permission"
d.on() / d.off()          -- 便捷开关
```

### 硬盘库（type = `drivebank`）

```lua
local bank = sys.device.get("drivebank@k3f9x2qm1abc")
bank.list()          -- 8 个槽的状态
local disk = bank.get(0)   -- 句柄 "drivebank@k3f9x2qm1abc#0"
fs.mount(disk, "/mnt/bank")
```

### 维度中继器（type = `relay`）

```lua
local relay = sys.device.get("relay@k3f9x2qm1abc")
relay.state()             -- { linked, peerAlive, peerDimension, ... }
relay.list()              -- 对端网络的所有设备
local lamp = relay.device("lamp@yyy")
```

---

## 电源：`sys.power`

```lua
sys.power.energy()     -- 当前 FE
sys.power.capacity()   -- 上限 FE
```

---

## 能力：`sys.has` / `sys.caps`

```lua
sys.has("audio")   -- 有没有扬声器
sys.caps()         -- {"terminal","cpu","ram","audio",...}
```

能力来自硬件模块：`cpu` `ram` `terminal` `audio` `net`，外加插着的硬盘算 `drive`。

---

## 事件：`sys.event`

```lua
-- on(name, extra..., fn)  回调必须是最后一个参数，中间是事件自己的参数
sys.event.on("key", fn)
sys.event.on("tick", fn)
sys.event.on("tick", 20, fn)     -- 每 20 tick
sys.event.on("click", fn)
sys.event.on("line", fn)
sys.event.on("input", fn)

sys.event.off(name)              -- 清空该事件
sys.event.off(name, fn)          -- 按函数
sys.event.off(handle)            -- 按句柄（回调参数 e.handle）
```

回调里返回 `false` 等价于退订。回调参数：

| 事件 | 字段 |
|:--|:--|
| `tick` | `handle`, `count` |
| `key` | `name`, `key`, `codepoint`, `ctrl`, `shift`, `alt` |
| `click` | `x`, `y`, `button`, `action` |
| `line` | `text` |
| `input` | `data` |

```lua
sys.event.on("key", function(e)
    if e.name == "q" then exit() end
end)

sys.event.on("tick", 20, function(e)
    draw()
end)
```

---

## 音频：`sys.sound`

```lua
sys.sound.volume(0.8)                         -- 整机音量 0..2
sys.sound.play("minecraft:entity.sheep.ambient", 1.0, 1.5)  -- id, 音量, 变调
sys.sound.tone(440, 100, 0.5, 1)              -- 频率, 毫秒, 音量, 波形
sys.sound.sequence({ ... })                   -- MIDI 序列
```

波形：`0` 正弦 `1` 方波 `2` 三角 `3` 锯齿 `4` 噪声
包络：`"perc"` `"pluck"` `"pad"` `"organ"`（缺省无）

序列条目：

```lua
{ note = 60, start = 0.0, len = 0.3, wave = 1, vol = 0.8, env = "pluck" }
{ sound = "minecraft:block.note_block.harp", start = 0.5, vol = 0.7, pitch = 1.0 }
{ freq = 880, start = 1.0, len = 0.2, wave = 0, vol = 0.5, env = "perc" }
```

---

## 无线：`sys.wireless`（会话制）

无线是**无状态硬件 + 会话**：卡本身不带距离，距离由脚本在调用时给；
不建会话时只收很低的待机费，会话开着就一直按距离费率扣电。

```lua
local w = sys.wireless

w.find(64)                    -- 扫描：64 格内可见的 AP（只是过滤缓存，不收费、不建会话，半径随意）
w.cost(64)                    -- 该距离的费率（FE/t），脚本自己算账用

w.open("ap@xxx", 64)          -- 建会话：需要该 AP 已批准过；返回 true 或 false, 原因
w.list()                      -- 当前会话所在网络的设备 → {id, type, ...}；没会话 → nil, "no session"
w.device("lamp@k3f9x2qm1")    -- 会话内的某台设备
w.close()                     -- 结束会话，立刻回待机

w.request("ap@xxx", "secret") -- 申请接入（长期关系，与距离无关）
w.status("ap@xxx")            -- "connected" / "disconnected" / "not found"
```

```lua
-- AP 侧（在 AP 所在网络的电脑上跑；经无线拿到的远端视图没有这些方法）
local ap = sys.device.get("ap@xxx")
for _, req in ipairs(ap.requests()) do
    if req.payload == "secret" then ap.approve(req.client) else ap.deny(req.client) end
end
ap.kick("客户端UUID")
```

### 距离档位与电费

| 距离 | 倍率 | 横跨 | 活跃费率 |
|:--|:--|:--|:--|
| 16 | 16×2⁰ | 1 区块半径 | 0.5 FE/t |
| 32 | 16×2¹ | 2 区块半径 | 2 FE/t |
| 64 | 16×2² | 4 区块半径 | 8 FE/t |
| 128 | 16×2³ | 8 区块半径 | 32 FE/t |

- `find(半径)` 的半径随意（只过滤缓存，免费）；`open()` 的距离只接受 `16 × 2^N`（上限 128），其它值返回 `"bad distance"`；
- 待机 **0.2 FE/t**（插着卡、开机、没会话），关机 0；
- 会话开着就按活跃费率扣，**没有超时自动回收**——什么时候关是脚本自己的事；
- 关机 / 重启 / 拆卡 / 拆方块都会清掉会话（不持久化）；
- 无界网卡（唯心）不看距离，固定 64 FE/t。

| 项 | 规则 |
|:--|:--|
| 跨维度 | **不行**（跨维度走中继器） |
| 距离起点 | 计算机方块所在位置（不是玩家位置） |
| 批准 | 仍然是长期关系，先 `request` 再批准；会话只是"这次开多远" |
| 三档权限 | `allowRead`（看/列设备）、`allowWrite`（`set`/`on`/`off`）、`allowStorage`（硬盘库 `get` + 挂载） |
| 远端限制 | 远端视图不能再 `requests/approve/deny/kick`，也不能用中继器（防链式跳网） |
| 请求负载 | 最多 **256 字符**；未处理 **60 秒**后自动拒绝 |

AP 自己的配置（公开/私有、自动批准、三档开关、容量、待批准列表）用**螺丝刀潜行右键**打开。

## 常见组合

**轮询设备并同步状态**

```lua
-- sys 已经是全局表，不用 import
local lamps = sys.device.all("lamp")

sys.event.on("tick", 10, function()
    for _, d in ipairs(lamps) do
        if not d.state().on then d.on() end
    end
end)
```

**挂载网络盘后读写**

```lua
local disk = sys.device.get("drivebank@k3f9x2qm1abc").get(0)
fs.mount(disk, "/mnt/data")
fs.write("/mnt/data/log.txt", "hello")
```

**定时播放**

```lua
sys.sound.sequence({
    { note = 60, start = 0.0, len = 0.3, wave = 1, env = "pluck" },
    { note = 64, start = 0.3, len = 0.3, wave = 1, env = "pluck" },
    { note = 67, start = 0.6, len = 0.5, wave = 1, env = "pluck" },
})
```
