# 实体预览

实体用注册名引用：`<entity id="minecraft:zombie"/>`，不写命名空间默认是 `minecraft`。
渲染走和背包里看人偶同一条原版管线，模型、动画、光照都是原版的。

## 基本写法

<entity id="minecraft:zombie"/>

## 换角度

`yaw` 是绕竖直轴转多少度（`180` 是正面），`pitch` 是俯仰多少度（正数从上方看），
默认 `180` 和 `12`：

<entity id="minecraft:creeper" yaw="30" pitch="25"/>

## 不同体型

不管多大，都在同一个框里按吃紧的一边等比缩放，不会被裁掉：

<entity id="minecraft:iron_golem"/>

<entity id="minecraft:oak_boat" yaw="200" pitch="20"/>

## 用 nbt 加数据

`nbt` 写 SNBT，和 `/summon` 后面那段一样。装备就是 `equipment`，槽位名和原版一致
（`head` / `chest` / `legs` / `feet` / `mainhand` / `offhand`）：

<entity id="minecraft:zombie" nbt="{equipment:{head:{id:'minecraft:diamond_helmet'},chest:{id:'minecraft:diamond_chestplate'},legs:{id:'minecraft:diamond_leggings'},feet:{id:'minecraft:diamond_boots'},mainhand:{id:'minecraft:diamond_sword'}}}"/>

## 附魔光效

物品组件照 `/give` 的写法放在每个物品自己的 `components` 里，附魔光效就是
`minecraft:enchantment_glint_override`：

<entity id="minecraft:armor_stand" yaw="150" nbt="{equipment:{chest:{id:'minecraft:diamond_chestplate',components:{'minecraft:enchantment_glint_override':true}},mainhand:{id:'minecraft:diamond_sword',components:{'minecraft:enchantment_glint_override':true}}}}"/>

原版实体认什么标签这里就能写什么：名字 `CustomName`、猫的项圈 `CollarColor`、
村民职业 `VillagerData`…… 不用为每个功能单独加属性。

## 依赖世界

实体是拿当前世界的注册表现造的，所以要进游戏才能看；主菜单里打开文档会显示红框说明。
