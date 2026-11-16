# 方块预览

`<block/>` 画单个方块，走的是结构预览同一条管线，所以方块模型、逐面明暗、
AO 都有；方块实体（箱子、告示牌、铃铛…）则走方块实体渲染器，几何和文字也都在。

## 基本写法

<block id="minecraft:crafting_table"/>

## 带方块状态

方块属性按原版写法挂在 id 后面的方括号里：

<block id="minecraft:oak_stairs[facing=east,half=top]"/>

## 换角度

和结构预览一样支持 `yaw` / `pitch`，默认 `-45` 和 `26`：

<block id="minecraft:furnace" yaw="30" pitch="40"/>

## 方块实体的方块

箱子、告示牌这类方块没有方块模型，几何全在方块实体渲染器里，预览时会照样画出来：

<block id="minecraft:chest"/>

<block id="minecraft:bell"/>

## 单格限制

`<block/>` 只画一个格子，多格方块只会出现一格：床只有床头或床尾、门只有上半扇或下半扇、
双箱子写了 `type=left` 就只有半截。要看完整的组合，用结构预览把每一格都放进去（见 [结构预览](03-structure.md)）。

## nbt 数据

`nbt` 写 SNBT，和 `/setblock ... {}` 后面的那段一样。方块实体靠它拿到内容，
比如告示牌的文字：

<block id="minecraft:oak_sign" nbt="{id:'minecraft:sign',front_text:{messages:['方块预览','','','']},back_text:{messages:['方块预览','','','']}}"/>

## 写错时

id 不存在会显示红框：

<block id="minecraft:not_a_block"/>
