import java.io.File
import java.util.zip.ZipFile

plugins {
    `java-library`
    `maven-publish`
    idea
    id("org.jetbrains.kotlin.jvm") version "2.4.0"
    id("net.neoforged.moddev") version "2.0.148"
}

// 从 gradle.properties 读取配置
val modVersion: String = property("modVersion") as String
val modGroupId: String = property("modGroupId") as String
val neoforgeVersion: String = property("neoforgeVersion") as String
val neoforgeVersionRange: String = property("neoforgeVersionRange") as String
val minecraftVersion: String = property("minecraftVersion") as String
val minecraftVersionRange: String = property("minecraftVersionRange") as String
val kffVersion: String = property("kffVersion") as String
val kffVersionRange: String = property("kffVersionRange") as String
val jeiVersion: String = property("jeiVersion") as String
val jvmVersion: String = property("jvmVersion") as String
val modId: String = property("modId") as String
val modName: String = property("modName") as String
val modLicense: String = property("modLicense") as String
val modDescription: String = property("modDescription") as String
val modAuthors: String = property("modAuthors") as String


version = modVersion
group = modGroupId

base {
    archivesName = modId
}

tasks.named<Wrapper>("wrapper") {
    // 在此定义 wrapper 属性，无需每次更新 gradlew.properties。
    // 切换为 Wrapper.DistributionType.ALL 会下载完整 Gradle 源码，
    // 鼠标悬停时会显示文档，但体积更大。切换后需运行两次 wrapper 任务。
    distributionType = Wrapper.DistributionType.BIN
}

sourceSets.main {
    resources {
        // 数据生成器的产物放 build 里，不进仓库；构建时自动生成（见下方 runData 依赖）
        srcDir(layout.buildDirectory.dir("generated/resources"))

        // 排除开发专用资源
        exclude("**/*.bbmodel")
        exclude("**/generated/resources/.cache/**")
    }
}

repositories {
    mavenLocal()
    mavenCentral()
    maven {
        name = "Kotlin for Forge"
        url = uri("https://thedarkcolour.github.io/KotlinForForge/")
    }
    // Jade（可选依赖）：Modrinth Maven
    exclusiveContent {
        forRepository {
            maven {
                name = "Modrinth"
                url = uri("https://api.modrinth.com/maven")
            }
        }
        filter { includeGroup("maven.modrinth") }
    }
    // JEI 及其附属库（mezz.jei / net.mezzdev.config）只从 BlameJared 拿
    maven {
        name = "BlameJared"
        url = uri("https://maven.blamejared.com")
        content {
            includeGroupByRegex("mezz\\.jei.*")
            includeGroupByRegex("net\\.mezzdev.*")
        }
    }
}

java.toolchain.languageVersion = JavaLanguageVersion.of(jvmVersion.toInt())

tasks.withType<JavaExec>().configureEach {
    javaLauncher = javaToolchains.launcherFor {
        languageVersion = JavaLanguageVersion.of(jvmVersion.toInt())
    }
}

neoForge {

    version = neoforgeVersion

    // 让普通 JUnit 测试也能在有 Minecraft 引导的环境里跑（注册表/方块可用），
    // 这样"要碰 MC 才能验"的逻辑不用每次都起整个服务端。
    // testedMod 要延迟解析：MDG 是在 afterEvaluate 里才登记默认 mod 的。
    unitTest {
        enable()
        testedMod.set(provider { mods.getByName(modId) })
    }

    runs {
        create("client") {
            client()
            systemProperty("neoforge.enabledGameTestNamespaces", modId)
        }

        create("server") {
            server()
            programArgument("--nogui")
            systemProperty("neoforge.enabledGameTestNamespaces", modId)
        }

        // 无头游戏内测试：/@GameTest 里的用例在真实世界里跑，跑完自己退出（退出码即结果）。
        // 用独立 gameDir，别把玩家/dev 世界弄脏。
        create("gameTestServer") {
            getType().set("gameTestServer")
            programArgument("--nogui")
            gameDirectory = layout.buildDirectory.dir("gametest")
            systemProperty("neoforge.enabledGameTestNamespaces", modId)
        }

        create("Data") {
            clientData()
            // 指定数据生成参数：模组 ID、输出目录、现有资源目录
            programArguments.addAll(
                "--mod", modId,
                "--output", layout.buildDirectory.dir("generated/resources").get().asFile.absolutePath,
                "--existing", file("src/main/resources/").absolutePath,
            )
        }

        configureEach {
            // 推荐日志标记：SCAN(模组扫描) REGISTRIES(注册事件) REGISTRYDUMP(注册表转储)
            systemProperty("forge.logging.markers", "REGISTRIES")

            // 控制台日志级别
            logLevel = org.slf4j.event.Level.DEBUG
        }
    }

    mods {
        // 定义模组与源代码的绑定，多模组项目每个模组定义一个
        create(modId) {
            sourceSet(sourceSets.main.get())
        }
    }
}


dependencies {
    implementation("thedarkcolour:kotlinforforge-neoforge:$kffVersion")

    // LuaJ：纯 Java 的 Lua 5.2 实现（MIT），用于设施里的可编程计算机。
    // 用 jarJar 嵌进 META-INF/jarjar/ 的嵌套 jar（FML 启动时自动挂载）：
    // 只写 implementation 的话，玩家装上去第一次跑脚本就 NoClassDefFoundError。
    // 版本范围是开放的（[3.0.1,)）：别的模组若提供了兼容实现/更新的 luaj，JarJar 会用它，不强行塞我们这份。
    implementation("org.luaj:luaj-jse:3.0.1")
    add("jarJar", "org.luaj:luaj-jse:3.0.1")

    // Jade（玉）：可选依赖，只在编译期和开发运行时出现；玩家不装也能玩
    compileOnly("maven.modrinth:jade:26.1.12+neoforge")
    runtimeOnly("maven.modrinth:jade:26.1.12+neoforge")

    // JEI：编译期用官方 API，开发运行时用完整模组，都从 BlameJared 仓库拉
    compileOnly("mezz.jei:jei-${minecraftVersion}-neoforge-api:$jeiVersion")
    runtimeOnly("mezz.jei:jei-${minecraftVersion}-neoforge:$jeiVersion")

    // 本地 jar 依赖示例（放 ./libs 目录）
    // implementation("blank:coolmod-${mc_version}:${coolmod_version}")

    // 文件依赖示例
    // implementation(files("libs/coolmod-${mc_version}-${coolmod_version}.jar"))

    // 子项目依赖示例
    // implementation(project(":myproject"))

    // 纯逻辑单元测试（Lua 沙箱等），不加载 Minecraft
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}


// ---------------------------------------------------------------- 轻量探针
// 环境（classpath / JVM / MC 版本）统一由本文件决定，脚本不再自己拼。

sourceSets {
    create("apiprobe") {
        kotlin.srcDir("tools/apiprobe/src")
        compileClasspath += sourceSets.main.get().runtimeClasspath
        runtimeClasspath += sourceSets.main.get().runtimeClasspath
    }
}

tasks.register<JavaExec>("apiprobe") {
    group = "verification"
    description = "脚本侧 API 回归：把 LuaSystemApi 装进裸 LuaJ 跑一遍无线/权限检查"
    classpath = sourceSets["apiprobe"].runtimeClasspath
    mainClass.set("ApiProbeKt")
    dependsOn("apiprobeClasses")
}

val vtScript = layout.projectDirectory.file("tools/vt/run.sh").asFile.absolutePath
// 重新生成基线：./gradlew --offline vt -PvtArgs=--update
val vtExtraArgs = (findProperty("vtArgs") as String?)?.let { listOf(it) } ?: emptyList()

tasks.register<Exec>("vt") {
    group = "verification"
    description = "终端包回归（规范断言 + 会话样本）。它故意只编 terminal + stdlib，验证终端零依赖"
    commandLine(listOf("bash", vtScript) + vtExtraArgs)
}

tasks.register<Exec>("classCount") {
    group = "verification"
    description = "打印编译出来的 class 数（骤降说明有文件被误删）"
    dependsOn("classes")
    // 用 Exec 而不是 doLast：任务动作里碰 Project 会破坏 configuration cache
    commandLine("bash", "-c", "find build/classes/kotlin/main -name '*.class' | wc -l")
}

// 展开模板中的占位属性到生成的资源文件
val generateModMetadata = tasks.register<ProcessResources>("generateModMetadata") {
    group = "build"
    description = "展开 neoforge.mods.toml 模板中的占位符到构建资源目录"
    val replaceProperties = mapOf(
        "minecraftVersion" to minecraftVersion,
        "minecraftVersionRange" to minecraftVersionRange,
        "neoforgeVersion" to neoforgeVersion,
        "neoforgeVersionRange" to neoforgeVersionRange,
        "kffVersionRange" to kffVersionRange,
        "modId" to modId,
        "modName" to modName,
        "modLicense" to modLicense,
        "modDescription" to modDescription,
        "modAuthors" to modAuthors,
        "modVersion" to modVersion,
    )
    inputs.properties(replaceProperties)
    expand(replaceProperties)
    from("src/main/templates")
    into("build/generated/sources/modMetadata")
}
// 将生成的元数据加入构建资源目录
sourceSets.main {
    resources.srcDir(generateModMetadata)
}
// 每次 IDE 同步时自动运行
neoForge.ideSyncTask(generateModMetadata)

// Maven 发布配置
publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            from(components["java"])
        }
    }
    repositories {
        maven {
            url = uri("file://$projectDir/repo")
        }
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

// IDEA 不再自动下载源码和 javadoc，需显式开启
idea {
    module {
        isDownloadSources = true
        isDownloadJavadoc = true
    }
}
