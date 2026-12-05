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

-- ---------- 列宽 ----------
--
-- 文本按 UTF-8 存：中文 3 字节占 2 列、ASCII 1 字节占 1 列。
-- 光标 col 一律存**字节下标**（便于 line:sub 切分），显示/定位时换算成列。
-- 终端那边（AnsiTerminal / TerminalText）也是按宽字符 2 列算，两边才对得上。

local function utf8_seqlen(b)
    if b < 0x80 then return 1
    elseif b < 0xE0 then return 2
    elseif b < 0xF0 then return 3
    else return 4
    end
end

-- 一个 UTF-8 字符是 1 列还是 2 列（CJK/全角 2 列，与 TerminalText.isWide 同口径）
local function cp_wide(cp)
    return (cp >= 0x1100 and cp <= 0x115F) or
        (cp >= 0x2E80 and cp <= 0xA4CF) or
        (cp >= 0xAC00 and cp <= 0xD7A3) or
        (cp >= 0xF900 and cp <= 0xFAFF) or
        (cp >= 0xFE30 and cp <= 0xFE4F) or
        (cp >= 0xFF00 and cp <= 0xFF60) or
        (cp >= 0xFFE0 and cp <= 0xFFE6) or
        (cp >= 0x1F300 and cp <= 0x1FAFF)   -- emoji
end

-- 解出 s 里第 i 字节开始的码点，返回 (码点, 字节长度)
local function decode_at(s, i)
    local b = s:byte(i)
    if not b then return 0, 1 end
    local n = utf8_seqlen(b)
    if n == 1 or i + n - 1 > #s then return b, 1 end
    local cp, ok = b, true
    if n == 2 then
        cp = b - 0xC0
    elseif n == 3 then
        cp = b - 0xE0
    else
        cp = b - 0xF0
    end
    for k = 1, n - 1 do
        local c = s:byte(i + k)
        if not c or c < 0x80 or c > 0xBF then ok = false break end
        cp = cp * 64 + (c - 0x80)
    end
    if not ok then return b, 1 end
    return cp, n
end

-- 字节下标 -> 显示列（从行首数到下标 i 之前）
local function col_of_byte(s, i)
    local col, pos = 0, 1
    while pos < i do
        local cp, n = decode_at(s, pos)
        if pos + n > i then break end
        col = col + (cp_wide(cp) and 2 or 1)
        pos = pos + n
    end
    return col
end

-- 显示列 -> 字节下标（落在宽字符中间就取该字符起点）
local function byte_of_col(s, want)
    local col, pos = 0, 1
    while pos <= #s do
        local cp, n = decode_at(s, pos)
        local w = cp_wide(cp) and 2 or 1
        if col + w > want then return pos end
        col = col + w
        pos = pos + n
    end
    return #s + 1
end

-- 按显示列截断（最多 maxCol 列，宽字符跨列就整字不显示）
local function take_cols(s, maxCol)
    if maxCol <= 0 then return "" end
    local out, col, pos = {}, 0, 1
    while pos <= #s do
        local cp, n = decode_at(s, pos)
        local w = cp_wide(cp) and 2 or 1
        if col + w > maxCol then break end
        out[#out + 1] = s:sub(pos, pos + n - 1)
        col = col + w
        pos = pos + n
    end
    return table.concat(out)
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
        -- 不换行，超宽按**显示列**截断（宽字符跨列就整字不显示）。
        -- 这里留满 cols 列：行尾多显示一个字符，光标才能停在最后一个字之后
        -- （只留 cols-1 时，光标到达行尾会被终端 CUP 夹到最后一列，看起来"移不到字的末尾"）。
        local visible = take_cols(raw, cols)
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
    -- 正文写满 content 行；每行都显式 \x1b[K 擦到行尾，
    -- 不靠 \r\n 顺推（行内内容变短时旧字符会留着）
    for idx = 1, #buffer do
        term.write(buffer[idx])
        term.write("\x1b[K")
        if idx < #buffer then term.write("\r\n") end
    end
    -- 状态栏：直接定位到最后一行，不再发 \r\n
    -- （正文已经写满 rows-1 行，再换行会把光标推到屏幕外触发滚动，
    -- 整屏上移一行 = 每次回车画面错位一行）
    term.write("\x1b[" .. content + 1 .. ";1H\x1b[90m " .. path)
    term.write("   Ctrl+S 保存" .. (dirty and " *" or "") .. "   Ctrl+D 退出\x1b[0m")

    -- 光标定位到当前行/列（setCursor 是 1 起的**显示列**，要把字节下标换算过去）。
    -- 列号夹到 cols：行尾光标 = 最后一个字之后的那一格，超出时停在最后一列。
    local cur = col
    if cur < 0 then cur = 0 end
    if cur > #cur_line() then cur = #cur_line() end
    -- col 是 0 起字节偏移，col_of_byte 收 1 起位置（数它之前的列），故传 cur+1。
    -- 少这个 +1 会把光标定位到最后一个字上而不是它之后（"光标叠字"）。
    local vcol = col_of_byte(cur_line(), cur + 1) + 1
    if vcol > cols then vcol = cols end
    if vcol < 1 then vcol = 1 end
    term.setCursor(vcol, row - top + 1)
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
            -- 退格删的是**一个字符**，不是一字节（否则中文会被削成半个）
            -- col 是 0 起的字节偏移，光标前那个字符的末字节在 1 起下标 col 处
            local from = col
            while from > 1 and line:byte(from) and line:byte(from) >= 0x80 and line:byte(from) < 0xC0 do
                from = from - 1
            end
            lines[row] = line:sub(1, from - 1) .. line:sub(col + 1)
            col = from - 1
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
            local _, n = decode_at(line, col + 1)
            lines[row] = line:sub(1, col) .. line:sub(col + 1 + n)
            dirty = true
        elseif row < #lines then
            lines[row] = line .. (lines[row + 1] or "")
            table.remove(lines, row + 1)
            dirty = true
        end
    elseif key == K.left then
        -- 按 UTF-8 字符边界左移一个字符（不是一字节）
        if col > 0 then
            local i = col - 1
            while i > 1 and line:byte(i) and line:byte(i) >= 0x80 and line:byte(i) < 0xC0 do
                i = i - 1
            end
            col = i
        end
    elseif key == K.right then
        if col < #line then
            local _, n = decode_at(line, col + 1)
            col = col + n
        end
    elseif key == K.up then
        if row > 1 then
            -- 保持显示列不变（宽字符行短了就贴到行尾）。
            -- col 0 起、col_of_byte/byte_of_col 1 起，换算时 +1/-1 对齐。
            local want = col_of_byte(cur_line(), col + 1)
            row = row - 1
            col = byte_of_col(cur_line(), want) - 1
        end
    elseif key == K.down then
        if row < #lines then
            local want = col_of_byte(cur_line(), col + 1)
            row = row + 1
            col = byte_of_col(cur_line(), want) - 1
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