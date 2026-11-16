# 配方

`<recipe/>` 只写配方 id，阅读器自己画工作台、槽位和箭头，不依赖 JEI。

## 工作台

<recipe id="minecraft:stick">木棍</recipe>

<recipe id="minecraft:oak_planks"/>

## 熔炉

<recipe id="minecraft:iron_ingot_from_smelting_iron_ore"/>

## 切石机

<recipe id="minecraft:stone_slab_from_stone_stonecutting"/>

## 说明

- 配方 id 省略命名空间时默认 `minecraft`
- 只支持原版的几种展示类型：工作台、熔炉、切石机、锻造；其它类型只画产物加一句说明
- 多人游戏里客户端拿不到配方表，会显示红框说明原因

## 写错时

<recipe id="minecraft:not_a_real_recipe"/>
