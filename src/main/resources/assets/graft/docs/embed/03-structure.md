# 结构预览

结构文件是原版的 `.nbt`，放在 `assets/<命名空间>/structure/<路径>.nbt`，
文档里用 `<structure id="命名空间:路径"/>` 引用，不写扩展名。

## 方块模型

自家搭的小屋：

<structure id="graft:demo/house"/>

原版生成的装置，带告示牌、比较器这些方块实体：

<structure id="graft:demo/generated"/>

## 大箱子

双箱子其实是两个箱子方块拼起来的：结构里把左右两格都存进去，
左半格写 `type=left`、右半格写 `type=right`（伙伴方向按原版规则），
预览时各画自己那半，合起来就是完整的大箱子：

小结构可以直接把结构数据写在文档里：`snbt` 属性的内容就是 `.nbt` 文件里那套标签
（`size`、`palette`、`blocks`），只是写成一行、字符串用单引号括起来：

<structure snbt="{size:[2,1,1],palette:[{Name:'minecraft:chest',Properties:{facing:'south',type:'right',waterlogged:'false'}},{Name:'minecraft:chest',Properties:{facing:'south',type:'left',waterlogged:'false'}}],blocks:[{pos:[0,0,0],state:0},{pos:[1,0,0],state:1}]}"/>

从存档导出的正经结构还是存成 `.nbt` 文件更省事（`assets/<命名空间>/structure/<路径>.nbt`，
用 `id` 引用）。

床、门、高花这些也是同样的道理，占几格就往结构里存几格，缺一格就只画出半截。
单格的 `<block/>` 只能画一格，双箱子只会画出你指定的那半截（详见 [方块预览](05-block.md)）。

## 换视角

`yaw` 是水平转角、`pitch` 是俯视角度，默认 `-45` 和 `26`。

<structure id="graft:demo/house" yaw="30" pitch="50"/>

## 流体

结构里的水存的是方块状态，`minecraft:water[level=0]` 是源头（满高），`level=1..7` 是流动水（高度逐级降低），`level=8`
是从上方落下的水。结构里存的是什么等级就按什么等级画：

<structure id="graft:demo/fluid"/>

左边是源头，中间沿水道逐格降低，右上是落下来的水柱。

## 尺寸

预览框最大 232 个 GUI 像素见方，结构再大就整体缩小；方块数上限 24000。
方块按真实模型顶点的包围盒居中，屋顶、台阶这类不满一格的形状也能贴边。

## 写错时

文件不存在或解析失败会显示红框：

<structure id="graft:demo/not_here"/>
