-- 在真实终端里跑游戏里写的 Lua 程序（把 term / on / import 映射到 ANSI + stdin）。
--
--   lua tools/graft-compat.lua /path/to/program.lua [libdir]
--
-- libdir 是可选的模块目录（游戏里"当前硬盘"的等价物），比如 .../images/demo/lib
--
-- 只依赖标准库：term.write 走 stdout，event.on("tick") 用秒表，event.on("key") 读 raw 模式 stdin。
-- 程序里用到 io/os/require 的地方照常可用（真 Lua 不限制），所以这是"向下兼容"的一层。

local out = io.stdout
local handlers = {}
local running = true

-- ---------------------------------------------------------------- term

local W, H = 80, 24
for _, probe in ipairs({ { "cols", "W" }, { "lines", "H" } }) do
    local p = io.popen("tput " .. probe[1] .. " 2>/dev/null")
    if p then
        local n = tonumber(p:read("*a") or "")
        p:close()
        if n and n > 0 then
            if probe[2] == "W" then W = n else H = n end
        end
    end
end

local term = {}
function term.write(s) out:write(s); out:flush() end
function term.setCursor(x, y) term.write("\27[" .. y .. ";" .. x .. "H") end
function term.clear() term.write("\27[2J\27[H") end
function term.alternate(on) term.write(on and "\27[?1049h" or "\27[?1049l") end
function term.size() return { width = W, height = H } end
_G.term = term

-- ---------------------------------------------------------------- 事件

local function register(event, fn)
    handlers[event] = handlers[event] or {}
    table.insert(handlers[event], fn)
end
local function unregister(event) handlers[event] = nil end
function _G.exit() running = false end

-- 和游戏里一致：事件只有命名空间写法 event.on(...)
_G.event = { on = register, off = unregister }

local function fire(event, arg)
    for _, fn in ipairs(handlers[event] or {}) do
        local ok, err = pcall(fn, arg)
        if not ok then io.stderr:write(tostring(err), "\n") end
    end
end

-- ---------------------------------------------------------------- 假设备 API

local devices = {}
local sys = {
    device = {
        list = function()
            local t = {}
            for i, d in ipairs(devices) do t[i] = { id = d.id, type = d.type } end
            return t
        end,
    },
    power = {
        energy = function() return 26919 end,
        capacity = function() return 100000 end,
    },
    log = { write = function(s) io.stderr:write(tostring(s), "\n") end },
    event = { on = function(e, f) _G.on(e, f) end },
}
function _G.import(name) return sys end

-- ---------------------------------------------------------------- 键盘

local GLFW = { up = 265, down = 264, right = 262, left = 263, tab = 258, enter = 257,
    backspace = 259, home = 268, fin = 269 }

local function key(keycode, codepoint, ctrl)
    fire("key", { key = keycode or 0, codepoint = codepoint or 0, ctrl = ctrl or false,
        shift = false, alt = false })
end

-- 返回 "quit" / "ok" / nil（没有输入）
local function read_key()
    local ch = io.stdin:read(1)
    if not ch then return nil end
    local b = ch:byte()
    if b == 27 then
        local rest = io.stdin:read(2) or ""
        if rest:sub(1, 1) == "[" then
            local c = rest:sub(2, 2)
            key(c == "A" and GLFW.up or c == "B" and GLFW.down or c == "C" and GLFW.right
                or c == "D" and GLFW.left or c == "H" and GLFW.home or c == "F" and GLFW.fin)
        else
            return "quit"
        end
    elseif b == 3 then
        return "quit"
    elseif b == 9 then
        key(GLFW.tab)
    elseif b == 13 or b == 10 then
        key(GLFW.enter)
    elseif b == 127 or b == 8 then
        key(GLFW.backspace)
    elseif b >= 32 then
        key(0, b)
    end
    return "ok"
end

-- ---------------------------------------------------------------- 启动

local program = arg[1]
if not program then
    io.stderr:write("usage: lua tools/graft-compat.lua <program.lua>\n")
    os.exit(1)
end
local dir = program:match("^(.*)/[^/]*$") or "."
package.path = dir .. "/?.lua;" .. dir .. "/lib/?.lua;" .. package.path
if arg[2] then package.path = arg[2] .. "/?.lua;" .. package.path end

os.execute("stty -icanon -echo min 0 time 1 2>/dev/null")
local ok, err = pcall(dofile, program)
if not ok then io.stderr:write("program error: " .. tostring(err) .. "\n") end

local last = os.time()
while running do
    local state = read_key()
    if state == "quit" then break end
    if os.time() ~= last then
        last = os.time()
        fire("tick")
    end
    if state == nil then os.execute("sleep 0.1") end
end

term.alternate(false)
term.write("\27[0m\27[?25h")
os.execute("stty sane 2>/dev/null")
