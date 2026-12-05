# 终端字体备份

这些是调试终端字体时试过的所有版本。当前模组实际使用的是 `current-in-mod.ttf`（目前为 Zpix 单字体等宽版）。

## 单一字体

| 文件 | 来源 | 授权 | 说明 |
|:--|:--|:--|:--|
| fusion-pixel-12px-zh_hans.full.ttf | TakWolf/fusion-pixel-font | OFL 1.1 | 原版 12px 等宽（未子集） |
| ark-pixel-12px-zh_hans.subset.ttf | TakWolf/ark-pixel-font | OFL 1.1 | 12px 等宽子集 |
| cubic-11.subset.ttf | ACh-K/Cubic-11 | OFL 1.1 | 原版子集（比例拉丁） |
| cubic-11.mono-advance700.ttf | 本地生成 | OFL 1.1 | 只改 advance（700/1400），不缩放 |
| cubic-11.mono-advance700-snap.ttf | 本地生成 | OFL 1.1 | 同上，偏移吸附到 1px 网格 |
| zpix.subset.ttf | SolidZORO/zpix-pixel-font | 以发布页授权为准 | 原版子集 |
| zpix.mono.ttf | 本地生成 | 以发布页授权为准 | 只改 advance（700/1400） |
| galmuri-mono-11.full.ttf | quiple/galmuri | OFL 1.1 | 韩文像素字体，中文覆盖 54% |
| sarasa-mono-sc.subset.ttf | be5invis/Sarasa-Gothic | OFL 1.1 | 矢量等宽子集 |
| monocraft.full.ttf | IdreesInc/Monocraft | OFL 1.1 | Minecraft 风格拉丁等宽（无中文） |
| noto-sans-mono-cjk-sc.subset.otf | Noto CJK | OFL 1.1 | CFF 轮廓，Minecraft 拒绝加载 |
| unifont-18.0.02.otf2ttf.ttf | GNU Unifont | GPL + 字体例外 | 已转 TTF，拉丁偏矮 |

## 混合字体

| 文件 | 组合 | 说明 |
|:--|:--|:--|
| hybrid-galmuri-cubic-v1 ~ v6 | Galmuri 拉丁 + Cubic 中文 | v6 为底边对齐、不拉伸 |
| hybrid-fusion-cubic-v1 ~ v3 | Fusion 拉丁 + Cubic 中文 | v3 中文 advance 1200 |
| hybrid-galmuri-cubic.ttf / hybrid-fusion-cubic.ttf | 上述混合的最新副本 | 与 v* 内容相近 |
| part-*.ttf | 混合前的拉丁/中文拆分件 | 便于重新拼装 |

## 许可

原始许可证在仓库根目录 `licenses/`：
- `cubic-11-OFL.txt`
- `ark-pixel-OFL.txt`
- `fusion-pixel-OFL.txt`
- `sarasa-gothic-OFL.txt`
- `galmuri-OFL.txt`

## 生成脚本

- `tools/make_monospaced.py`：把比例字体改成半角/全角两档等宽，只改 advance（可选用 1px 吸附）。
