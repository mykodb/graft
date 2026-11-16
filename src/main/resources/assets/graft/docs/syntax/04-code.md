# 代码块

代码块保留原始换行、不折行，语言名写在开头的三个反引号后面。
超出可用宽度时容器自己横向滚动，也可以按住 `Shift` 滚滚轮平移。

## Kotlin

```kotlin
fun layout(document: DocDocument, font: Font, width: Int): DocLayout {
    // 只有排版层测量文字，UI 层不再量
    return DocLayoutEngine.layout(document, font, width)
}
```

## JSON

```json
{
  "modId": "graft",
  "docs": "assets/graft/docs",
  "version": 2
}
```

## JavaScript

```js
const reader = new DocumentReader("graft");
reader.load("docs/index.md").then(doc => console.log(doc.title));
```

## Lua

```lua
local function count(items)
    -- 注释会变灰
    local total = 0
    for _, item in ipairs(items) do
        total = total + #item
    end
    return total
end
```

## 没有语言名

```text
没有语言名时按纯文本画，只做等宽和底色，不做语法高亮。
```

## 超长行

下面这行故意写得很长，用来检查横向滚动和右侧渐隐是否正常，读完这一行要拖一下才能看到结尾：

```text
这是一个非常长的代码行，放在这里是为了确认容器的横向滚动条会出现，并且不会把整页的正文宽度撑开，也不会让代码块里的文字被换行折断成两行显示。
```
