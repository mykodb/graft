# 错误提示

这一页专门放写错的情况，用来对照报错长什么样。写法正确的例子分别在
[物品](embed/01-item.md)、[配方](embed/02-recipe.md)、[结构](embed/03-structure.md)、[实体](embed/04-entity.md) 里。

## 行内物品

句子里的物品 id 写错时，行内只占一个格子，悬停有提示：

合成要一块 <item id="minecraft:not_a_real_item"/> 试试，后面这段文字紧挨着它，看看会不会压字。

缺 id 也走同一条路：这里 <item count="3"/> 什么都没有。

正确的对照：一块 <item id="minecraft:diamond"/> 和一根 <item id="minecraft:stick" count="2"/>。

## 块级物品

单独一行的物品卡，写错时占一整条：

<item id="minecraft:not_a_real_item" count="2"/>

缺 id 的块级写法：

<item count="3"/>

## 未登记的标签

只认白名单里的标签，别的一律当文字：

写错标签名不会报错：<badge text="hello"/>。

## 配方

配方 id 不存在：

<recipe id="minecraft:not_a_real_recipe"/>

不带命名空间也认，默认是 minecraft，下面这张会正常画出来：

<recipe id="stick"/>

## 结构

结构文件不存在，或者 `.nbt` 解析失败：

<structure id="graft:demo/not_here"/>

## 实体

实体注册名不存在：

<entity id="minecraft:not_an_entity"/>

## 空文档

这一篇之外的文档如果读不出来，打开时会在正文位置提示，不会白屏。

## 流体

不存在的流体 id，行内是一个红框问号（悬停看原因），块级会显示红框文案：

<fluid id="minecraft:not_a_fluid"/>

正确的写法见 [流体预览](embed/06-fluid.md)。
