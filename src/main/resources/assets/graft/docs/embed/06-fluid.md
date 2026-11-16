# 流体预览

`<fluid/>` 用流体自己的静止贴图画成图标。行内是一个 16×16 的小图标，块级是图标加名字：

水：<fluid id="minecraft:water"/> 岩浆：<fluid id="minecraft:lava"/>

块级写法，默认 32×32：

<fluid id="minecraft:water"/>

## 尺寸

用 `size` 属性放大或缩小（8–256）：

<fluid id="minecraft:lava" size="64" label="岩浆"/>

## 只有静止态

图标只有静止贴图，没有水位、坡度和流动动画；要看立体的水请用 `<block/>`
或结构（见 [方块预览](05-block.md)、[结构预览](03-structure.md)）。

## 写错时

不存在的流体 id 会显示红框：

<fluid id="minecraft:not_a_fluid"/>
