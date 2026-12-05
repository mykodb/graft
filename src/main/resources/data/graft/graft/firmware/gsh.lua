-- gsh：graft 的交互式 shell（命令表实现）
--
-- 事件驱动：不开阻塞循环，开机注册 event.on("key") 回调，
-- 每次按键累积一行，回车时查命令表执行。
--
-- 命令表是静态映射：命令单词 → 函数。敲什么跑什么。
--
-- 依赖的系统 API：
--   fs.list / fs.read           文件
--   term.write / term.clear     终端
--   sys.cwd / sys.cd            当前目录（与挂载树统一）
--   event.on("key", fn)         输入（事件模型，不是阻塞 pull）
--   run(path, args?)            启动子程序（相对路径按 cwd 解析）
--   exit(code)                  结束本程序

local command = {}

-- 前台标记：edit/run 启动的前台程序接管屏幕时置真，抑制 gsh 画提示符。
-- 放这儿是为了让前面的命令实现能读写（它们运行时早已初始化）。
local foreground = false

-- 把一条命令拆成参数（支持引号）
local function split_args(text)
    local parts, field = {}, ""
    local in_q = nil
    for i = 1, #text do
        local c = text:sub(i, i)
        if in_q then
            if c == in_q then in_q = nil else field = field .. c end
        elseif c == '"' or c == "'" then
            in_q = c
        elseif c == " " or c == "\t" then
            if #field > 0 then parts[#parts + 1] = field; field = "" end
        else
            field = field .. c
        end
    end
    if #field > 0 then parts[#parts + 1] = field end
    return parts
end

-- 相对路径基于 cwd 补齐（和运行时解析一致，给 help/回显用，不必处理 /rom）
local function qualify(path)
    if path:match("^/") or path == "rom/" or path:find("^rom/", 1) then return path end
    local base = sys.cwd() or ""
    if base == "" then return path end
    return base .. "/" .. path
end

-- ---------- 交互式 Lua REPL（state + helpers 先于命令表定义，供 command["lua"] 闭包捕获） ----------

local repl = false        -- 处于交互式 Lua REPL 模式
local repl_buf = ""       -- 多行续接时的累积源码
local repl_cont = false   -- 正在等续行

-- 值 → 一行文本（字符串带引号、表递归一层、避免循环引用）
local function repr(v, seen)
    seen = seen or {}
    local t = type(v)
    if t == "nil" then return "nil"
    elseif t == "number" then return string.format("%g", v)
    elseif t == "string" then return string.format("%q", v)
    elseif t == "boolean" then return tostring(v)
    elseif t == "function" then
        local n = debug.getinfo(v, "n").name
        return "function: " .. (n or "?")
    elseif t == "table" then
        if seen[v] then return "<cyclic>" end
        seen[v] = true
        local parts = {}
        for k, val in pairs(v) do
            if #parts >= 50 then parts[#parts + 1] = "..."; break end
            parts[#parts + 1] = repr(k, seen) .. "=" .. repr(val, seen)
        end
        return "{" .. table.concat(parts, " ") .. "}"
    else
        return tostring(v)
    end
end

-- 编译错误是否表示"输入未完成"（多行继续等待）
local function incomplete(err)
    return err ~= nil and err:find("<eof>", 1, true) ~= nil
end

-- 剥掉 "repl:1: " 这样的前缀，只留错误本体
local function clean_err(err)
    local s = tostring(err or "")
    return (s:gsub("^.-%d+: ", ""))
end

-- 求值一行：先当表达式（打印结果），再当语句（执行不打印）；返回 "ok"|"incomplete"
local function repl_eval(src)
    -- 表达式：return (src) —— 编译通过就把值打出来
    local ef = load("return (" .. src .. ")", "repl", "t")
    if ef then
        local ok, res = pcall(ef)
        if ok then
            if res ~= nil then term.write(repr(res) .. "\r\n") end
            return "ok"
        end
        term.write("lua: " .. clean_err(res) .. "\r\n")
        return "ok"
    end
    -- 语句
    local df, derr = load(src, "repl", "t")
    if df then
        local ok, res = pcall(df)
        if not ok then term.write("lua: " .. clean_err(res) .. "\r\n") end
        return "ok"
    end
    -- 都编不过：若是未完成输入则多行续接，否则打印错误
    if incomplete(derr) then return "incomplete" end
    term.write("lua: " .. clean_err(derr) .. "\r\n")
    return "ok"
end

-- ---------- 命令实现 ----------

command["help"] = function()
    term.write("gsh commands:\r\n")
    term.write("  help              show this help\r\n")
    term.write("  ls [dir]          list files\r\n")
    term.write("  cd <dir>          change directory\r\n")
    term.write("  cat <file>        print file\r\n")
    term.write("  edit <file>       edit file\r\n")
    term.write("  run <file> [args] run a program\r\n")
    term.write("  lua               interactive Lua REPL\r\n")
    term.write("  clear             clear output\r\n")
    term.write("  exit              leave gsh\r\n")
end

command["ls"] = function(args)
    local dir = args[1]
    local target = qualify(dir or "")
    local list = fs.list(target)
    if list == nil or #list == 0 then
        term.write("(empty)\r\n")
        return
    end
    local names = {}
    for i = 1, #list do names[#names + 1] = tostring(list[i]) end
    table.sort(names)
    for i = 1, #names do term.write(names[i] .. "  ") end
    term.write("\r\n")
end

command["cd"] = function(args)
    local target = args[1] or "/"
    local ok, err = sys.cd(target)
    if not ok then term.write("cd: " .. tostring(err) .. "\r\n") end
end

command["cat"] = function(args)
    if #args == 0 then
        term.write("cat: usage: cat <file>\r\n")
        return
    end
    local content = fs.read(qualify(args[1]))
    if content == nil then
        term.write("cat: no such file: " .. args[1] .. "\r\n")
    else
        term.write(content)
        if content:sub(-1) ~= "\n" then term.write("\r\n") end
    end
end

command["edit"] = function(args)
    if #args == 0 then
        term.write("edit: usage: edit <file>\r\n")
        return
    end
    local code, err = run("/rom/edit.lua", { qualify(args[1]) })
    if type(code) ~= "number" then
        term.write("edit: " .. tostring(err or "no such file") .. "\r\n")
    else
        foreground = true   -- 前台程序接管屏幕：别再画提示符
    end
end

command["run"] = function(args)
    if #args == 0 then
        term.write("run: usage: run <file> [args...]\r\n")
        return
    end
    local path = args[1]
    if not path:match("^/") and not path:find("^rom/", 1) then
        local base = sys.cwd() or ""
        if base ~= "" then path = base .. "/" .. path end
    end
    local argv = {}
    for i = 2, #args do argv[#argv + 1] = args[i] end
    local code, err
    if #argv == 0 then
        code, err = run(path)
    else
        code, err = run(path, argv)
    end
    if type(code) ~= "number" then
        term.write("run: " .. tostring(err or "no such file") .. "\r\n")
    else
        foreground = true
    end
end

command["lua"] = function()
    repl = true
    repl_buf = ""
    repl_cont = false
    term.write("graft Lua 5.2 — type exit() to return to gsh\r\n")
    term.write("lua> ")
end

-- ---------- 待执行队列 ----------
--
-- 命令不在按键回调里同步跑完：键盘事件那次唤醒只有 CPU 档位那几毫秒预算，
-- `ls`/`cat`/`edit`/`run` 这种要读写盘、起子程序的操作会直接超时。
-- 这里只入队，真正的执行放到每 tick 的 tick 回调里（那档预算够用），
-- 键盘回调只负责攒行、入队、画提示符。

local pending = {}    -- 待执行的已提交命令

-- 前置声明：Lua 是词法作用域，exec_one 里引用 prompt_str 必须在它之前 local 一次，
-- 否则取到的是全局 nil（"运行时它已经定义了"救不了前向引用）。
local prompt_str

local function exec_one(item)
    if item.repl then
        local raw = item.raw
        local src = repl_cont and (repl_buf .. "\n" .. raw) or raw
        local st = repl_eval(src)
        if st == "incomplete" then
            repl_buf = src
            repl_cont = true
        else
            repl_buf = ""
            repl_cont = false
        end
        if not foreground then term.write(prompt_str()) end
        return
    end
    local parts = split_args(item.raw)
    if #parts > 0 then
        local fn = command[parts[1]]
        if fn == nil then
            term.write("gsh: unknown command: " .. parts[1] .. "\r\n")
        else
            local argv = {}
            for i = 2, #parts do argv[#argv + 1] = parts[i] end
            local okc, err = pcall(fn, argv)
            if not okc then term.write("gsh: " .. tostring(err) .. "\r\n") end
        end
    end
    if not foreground then term.write(prompt_str()) end
end

local function run_pending()
    while #pending > 0 do
        exec_one(table.remove(pending, 1))
    end
end

-- ---------- shell 状态 ----------

local line = ""        -- 当前正在编辑的行
local curs = 0         -- 光标在行内的偏移
local running = false  -- 子程序运行中则忽略按键（作为命令表其实用不到，保留）
local history = {}     -- 已提交的命令历史（新的在末尾）
local history_idx = 0  -- 浏览历史时的位置；0 = 正在编辑新行
local max_history = 50

-- 当前提示符：续行 / Lua REPL / 普通 shell
prompt_str = function()
    if repl_cont then return "..> "
    elseif repl then return "lua> "
    else return "gsh> " end
end

local function redraw()
    term.write("\r\x1b[K")               -- 回到行首并清行
    term.write(prompt_str() .. line)
    local tail = #line - curs
    if tail > 0 then term.write(string.rep("\x08", tail)) end
end

-- 提交一行：进历史（去空、去最近重复），然后执行
local function submit(raw)
    if raw ~= "" and (history[#history] or "") ~= raw then
        history[#history + 1] = raw
        if #history > max_history then table.remove(history, 1) end
    end
    history_idx = #history + 1
end

-- 回车 / 退格 / 方向键 / 字符都在这里累积
local function on_key(ev)
    local name = ev.name
    if name == "enter" or name == "kp_enter" then
        term.write("\r\n")
        local raw = line
        line = ""
        curs = 0
        submit(raw)
        if repl then
            -- 交互式 Lua：exit() 退出；否则等 tick 回调里求值（同样不能占按键预算）
            if raw:match("^%s*exit%s*%(") then
                repl = false
                repl_buf = ""
                repl_cont = false
                if not foreground then term.write(prompt_str()) end
            else
                pending[#pending + 1] = { repl = true, raw = raw }
            end
        else
            -- 不在这里同步执行（预算只有几毫秒），排进队列由 tick 回调消费
            pending[#pending + 1] = { repl = false, raw = raw }
        end
    elseif name == "backspace" then
        if curs > 0 then
            line = line:sub(1, curs - 1) .. line:sub(curs + 1)
            curs = curs - 1
        end
        redraw()
    elseif name == "delete" then
        if curs < #line then
            line = line:sub(1, curs) .. line:sub(curs + 2)
            redraw()
        end
    elseif name == "left" then
        if curs > 0 then curs = curs - 1 end
        redraw()
    elseif name == "right" then
        if curs < #line then curs = curs + 1 end
        redraw()
    elseif name == "home" then
        curs = 0
        redraw()
    elseif name == "end" then
        curs = #line
        redraw()
    elseif name == "up" then
        if history_idx > 1 then
            history_idx = history_idx - 1
            line = history[history_idx]
            curs = #line
            redraw()
        end
    elseif name == "down" then
        if history_idx <= #history then
            history_idx = history_idx + 1
            line = history[history_idx] or ""
            curs = #line
            redraw()
        end
    else
        local cp = ev.codepoint
        if cp ~= nil and cp >= 32 and cp < 0x7f then
            line = line:sub(1, curs) .. string.char(cp) .. line:sub(curs + 1)
            curs = curs + 1
            redraw()
        end
    end
end

-- ---------- 启动 ----------

-- 宿主在"前台程序退出"（run 启动的子程序 scope 空转被弹出）后通知 shell：
-- 清掉前台标记并重画提示符。名字 `fg_exit` 是 shell 与宿主约定的私有事件。
event.on("fg_exit", function()
    if foreground then
        foreground = false
        term.write("\r\x1b[K")
        term.write(prompt_str())
    end
end)

event.on("key", on_key)

-- 每 tick 检查一次待执行队列：命令在这里跑，而不是在按键回调里
event.on("tick", function()
    if #pending > 0 then run_pending() end
end)

term.clear()
term.write("gsh — graft shell\r\n")
term.write("gsh> ")
