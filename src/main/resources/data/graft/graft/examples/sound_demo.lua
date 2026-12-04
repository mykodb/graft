-- 音频能力展示：波形 / 包络 / 和弦 / 原版音色变调 / 噪声
local snd = sys.sound

local function show(text)
    term.write(text .. "\r\n")
end

snd.volume(0.8)

show("[sound] 波形：正弦 / 方波 / 三角 / 锯齿 / 噪声")
local t = 0.0
for _, w in ipairs({ 0, 1, 2, 3, 4 }) do
    snd.sequence({
        { freq = 440, start = t, len = 0.25, wave = w, vol = 0.6, env = "organ" },
    })
    t = t + 0.3
end
sleep(t + 0.3)

show("[sound] 包络：打击 / 拨弦 / 铺底 / 持续")
snd.sequence({
    { freq = 330, start = 0.0, len = 0.15, wave = 1, vol = 0.7, env = "perc" },
    { freq = 330, start = 0.3, len = 0.50, wave = 1, vol = 0.7, env = "pluck" },
    { freq = 330, start = 0.9, len = 1.00, wave = 2, vol = 0.6, env = "pad" },
    { freq = 330, start = 2.1, len = 0.80, wave = 0, vol = 0.5, env = "organ" },
})
sleep(3.1)

show("[sound] 和弦：C 大三（C4 E4 G4）")
snd.sequence({
    { note = 60, start = 0.0, len = 0.8, wave = 1, vol = 0.5, env = "pluck" },
    { note = 64, start = 0.0, len = 0.8, wave = 1, vol = 0.5, env = "pluck" },
    { note = 67, start = 0.0, len = 0.8, wave = 1, vol = 0.5, env = "pluck" },
})
sleep(1.0)

show("[sound] 原版音色变调：羊 / 村民 / 铁砧 / 音符盒")
snd.sequence({
    { sound = "minecraft:entity.sheep.ambient", start = 0.0, vol = 0.6, pitch = 1.0 },
    { sound = "minecraft:entity.sheep.ambient", start = 0.4, vol = 0.6, pitch = 1.5 },
    { sound = "minecraft:entity.villager.ambient", start = 0.8, vol = 0.6, pitch = 0.8 },
    { sound = "minecraft:block.anvil.land", start = 1.2, vol = 0.5, pitch = 0.6 },
    { sound = "minecraft:block.note_block.harp", start = 1.6, vol = 0.8, pitch = 1.0 },
})
sleep(2.2)

show("[sound] 打字机滴答（噪声 + 打击包络）")
local clicks = {}
for i = 0, 9 do
    clicks[#clicks + 1] = { freq = 0, start = i * 0.07, len = 0.05, wave = 4, vol = 0.35, env = "perc" }
end
snd.sequence(clicks)
for _ = 1, 10 do
    term.write(".")
    sleep(0.07)
end
term.write("\r\n")
sleep(0.3)

show("[sound] 完成")
