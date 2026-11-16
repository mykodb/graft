# 物品

`<item/>` 有两种用法：行内只画图标，单独一行会画成物品卡。

## 行内图标

合成一把剑要两块 <item id="minecraft:diamond"/> 和一根 <item id="minecraft:stick"/>，
图标只占文字高度，后面紧跟着的文字不会错位。

## 块级物品卡

<item id="minecraft:diamond_sword"/>

## 带数量

数量角标和游戏里一样画在右下角：

<item id="minecraft:stick" count="16"/>

行内也能带数量：<item id="minecraft:apple" count="3"/> 个苹果。

## 用 nbt 加组件

`nbt` 写 SNBT，和 `/give @s <物品 nbt>` 一样，物品组件、附魔、自定义名字都能带。
`id` 和 `count` 不必在 nbt 里重复写，渲染时会自动补上（自己写了以 nbt 为准）：

<item id="minecraft:diamond_sword" nbt="{components:{'minecraft:enchantment_glint_override':true}}"/>

行内也行：<item id="minecraft:golden_apple" nbt="{count:3}"/>

## 写错时

id 不存在会显示红框，悬停有提示：

<item id="minecraft:not_a_real_item"/>

缺 id 走同一条路：

<item count="3"/>

## 支持的 id

原版的物品 id 都行，模组加的也能用，命名空间省略时默认 `minecraft`。
