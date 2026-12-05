# 终端回归测试台（tools/vt）

改 `src/main/kotlin/cn/mykodb/graft/computer/terminal/` 之前和之后各跑一遍。

## 跑

```bash
./gradlew --offline vt            # 推荐入口（等价于下面的脚本）
tools/vt/run.sh                   # 规范断言 + 会话样本
tools/vt/run.sh --update          # 重新生成样本基线（.screen）
./gradlew --offline vt -PvtArgs=--update
```

脚本故意只编 `src/main/kotlin/.../terminal/*.kt` + 测试源码（连 MC 都不进 classpath），
这是"终端包零依赖"的隔离证明，所以它不走 gradle 的整包 classpath。

不依赖 gradle（本机 `~/.gradle` 只读），直接用 kotlinc-embeddable + 缓存 jar 编译。

## 组成

| 文件 | 作用 |
|:--|:--|
| `src/ConformanceTest.kt` | 规范断言，把 `terminal/README.md` 的规则逐条变成检查（控制字符、光标/擦除/编辑、制表位、颜色、属性、滚动区、宽字符、查询应答、OSC、分块输入） |
| `src/CorpusTest.kt` | 真实会话回归：`corpus/` 下的 `.raw` 字节流 → 渲染 → 与同名 `.screen` 逐字比对 |
| `corpus/` | 样本；文件名里的 `_WxH`（如 `_100x30`）指定尺寸，默认 80×24 |

## 加样本

1. 抓一段真实字节流（pty 里跑 nvim / lazy / htop / fastfetch 之类）：

   ```bash
   env -u NO_COLOR TERM=xterm-256color script -qfc "nvim --clean file" /dev/null \
     | head -c 200000 > corpus/nvim-scroll_80x24.raw
   ```

   或者用 `PtyBridge` 的驱动脚本（见 `computer/dev/PtyBridge.kt`）把交互序列录下来。

2. 生成基线：`tools/vt/run.sh --update`
3. 提交 `.raw` 和 `.screen`。

## 规矩

- **不要手改 `.screen`**：确认变化是有意的，再跑 `--update`；
- 改解析器后两组必须都绿；
- 新增/修改序列时，先在 `ConformanceTest.kt` 加一条断言，再改代码。
