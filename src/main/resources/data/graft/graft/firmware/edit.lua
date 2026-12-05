-- edit：graft 的行编辑器（Lua 实现）
--
-- 用法：edit <file>，或经 gsh 的 `edit <file>` 启动。文件相对路径按当前目录解析。
-- 依赖的 API：
--   fs.read / fs.write / fs.list     文件
--   term.write / term.clear / term.setCursor / term.alternate   终端
--   event.on("key", fn) / event.off  输入
--   exit(code)                       退出（回到调用者）

local path = arg and arg[1]
if not path or path == "" then
    term.write("edit: usage: edit <file>\n")
    exit(1)
end

-- ---------- 状态 ----------

local lines = {}
-- 把文件内容按行拆开；空文件 = 一行空串
local function load_text(text)
    if text == nil then return { "" } end
    local out = {}
    local start = 1
    while true do
        local nl = text:find("\n", start, true)
        if nl == nil then
            out[#out + 1] = text:sub(start)
            break
        end
        out[#out + 1] = text:sub(start, nl - 1)
        start = nl + 1
    end
    if #out == 0 then out[1] = "" end
    return out
end

lines = load_text(fs.read(path))

local row = 1          -- 当前行（1 起）
local col = 0          -- 光标列偏移
local dirty = false
local top = 1          -- 视口顶行
local quit = false

local function cur_line()
    return lines[row] or ""
end

local function clamp_view()
    local size = term.size()
    local rows = size.height or 20
    local content = rows - 1
    if content < 1 then content = 1 end
    if row < top then top = row end
    if row >= top + content then top = row - content + 1 end
    return content
end

-- 把整屏（视口内的行）画出来，光标放最后
local function render()
    local size = term.size()
    local rows = size.height or 20
    local cols = size.width or 40
    local content = clamp_view()

    local buffer = {}
    local vrow = 1
    for i = top, math.min(top + content - 1, #lines) do
        local raw = lines[i] or ""
        -- 计算这行里该从哪开始显示（视口左移，简单实现：不换行，超宽截断）
        local visible = raw:sub(1, cols - 1)
        if i == row then
            local cur = col
            if cur < 0 then cur = 0 end
            if cur > #raw then cur = #raw end
            buffer[#buffer + 1] = "\x1b[37m" .. visible .. "\x1b[0m"
        else
            buffer[#buffer + 1] = visible
        end
        vrow = vrow + 1
    end
    while vrow <= content do
        buffer[#buffer + 1] = ""
        vrow = vrow + 1
    end

    term.clear()
    term.write(table.concat(buffer, "\r\n"))
    -- 状态栏
    term.write("\r\n\x1b[90m " .. path)
    term.write("   Ctrl+S 保存" .. (dirty and " *" or "") .. "   Ctrl+D 退出\x1b[0m")

    -- 光标定位到当前行/列（setCursor(col, row) 1 起）
    local cur = col
    if cur < 0 then cur = 0 end
    if cur > #cur_line() then cur = #cur_line() end
    term.setCursor(cur + 1, row - top + 1)
end

local function save()
    local ok = fs.write(path, table.concat(lines, "\n"))
    dirty = false
    return ok or false
end

-- ---------- 按键 ----------

local K = {
    enter = 257, kp_enter = 335, backspace = 259, delete = 261,
    left = 263, right = 262, up = 265, down = 264,
    home = 268, last = 269, tab = 258,
}

-- 码点 → UTF-8 字节串。
-- string.char 只收 0..255，直接喂中文/emoji 的码点会抛 invalid value
-- （编辑中文时每敲一个字就崩一次）。按 UTF-8 规则自己编。
local function utf8_char(cp)
    if type(cp) ~= "number" or cp < 0 or cp > 0x10FFFF then return nil end
    if cp < 0x80 then return string.char(cp) end
    if cp < 0x800 then
        return string.char(0xC0 + math.floor(cp / 0x40), 0x80 + cp % 0x40)
    end
    if cp < 0x10000 then
        return string.char(
            0xE0 + math.floor(cp / 0x1000),
            0x80 + math.floor(cp / 0x40) % 0x40,
            0x80 + cp % 0x40
        )
    end
    return string.char(
        0xF0 + math.floor(cp / 0x40000),
        0x80 + math.floor(cp / 0x1000) % 0x40,
        0x80 + math.floor(cp / 0x40) % 0x40,
        0x80 + cp % 0x40
    )
end

local function on_key(ev)
    if quit then return end
    local key = ev.key or 0
    local cp = ev.codepoint or 0

    if ev.ctrl and key == 83 then           -- Ctrl+S 保存
        save()
        render()
        return
    end
    if ev.ctrl and key == 68 then           -- Ctrl+D 退出
        quit = true
        event.off("key", on_key)
        term.alternate(false)
        term.clear()
        if dirty then term.write("edit: 未保存的更改已丢弃\n") end
        exit(0)
        return
    end

    local line = cur_line()
    if key == K.enter or key == K.kp_enter then
        local head = line:sub(1, col)
        local tail = line:sub(col + 1)
        lines[row] = head
        table.insert(lines, row + 1, tail)
        row = row + 1
        col = 0
        dirty = true
    elseif key == K.backspace then
        if col > 0 then
            lines[row] = line:sub(1, col - 1) .. line:sub(col + 1)
            col = col - 1
            dirty = true
        elseif row > 1 then
            local prev = lines[row - 1]
            col = #prev
            lines[row - 1] = prev .. line
            table.remove(lines, row)
            row = row - 1
            dirty = true
        end
    elseif key == K.delete then
        if col < #line then
            lines[row] = line:sub(1, col) .. line:sub(col + 2)
            dirty = true
        elseif row < #lines then
            lines[row] = line .. (lines[row + 1] or "")
            table.remove(lines, row + 1)
            dirty = true
        end
    elseif key == K.left then
        if col > 0 then col = col - 1 end
    elseif key == K.right then
        if col < #line then col = col + 1 end
    elseif key == K.up then
        if row > 1 then
            row = row - 1
            local l = cur_line()
            if col > #l then col = #l end
        end
    elseif key == K.down then
        if row < #lines then
            row = row + 1
            local l = cur_line()
            if col > #l then col = #l end
        end
    elseif key == K.home then
        col = 0
    elseif key == K.last then
        col = #line
    elseif key == K.tab then
        lines[row] = line:sub(1, col) .. "    " .. line:sub(col + 1)
        col = col + 4
        dirty = true
    elseif not ev.ctrl and cp >= 32 then
        local ch = utf8_char(cp)
        if ch then
            lines[row] = line:sub(1, col) .. ch .. line:sub(col + 1)
            col = col + #ch
            dirty = true
        end
    end
    render()
end

-- ---------- 启动 ----------

term.alternate(true)
event.on("key", on_key)
render()