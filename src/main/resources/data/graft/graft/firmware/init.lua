-- 固件引导（只读）
--
-- 职责：
--   1) 跑系统盘上的配置 /init.lua（失败只打印，不阻断）
--   2) 有 /rom/gsh.lua 就交给它（本版本 gsh 还是占位，由固件回退）

if fs.read("/init.lua") then
    local ok, err = pcall(dofile, "/init.lua")
    if not ok then
        print("[boot] config error: " .. tostring(err))
    end
end

if fs.read("/rom/gsh.lua") then
    return run("/rom/gsh.lua")
end

