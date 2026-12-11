pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
        maven { url = uri("https://dl.bintray.com/rikkaw/Shizuku") }
        maven { url = uri("https://api.xposed.info/") }
        maven { url = uri("https://oss.sonatype.org/content/repositories/snapshots") }
    }
}

rootProject.name = "Operit"

// 本地构建缓存：CI 里会把 .gradle/build-cache 持久化到 Actions cache，
// 跨 run 复用编译产物。1448 个 Kotlin 文件的 app 模块全量编译约 40 分钟，
// 命中缓存后增量部分只需几分钟。
buildCache {
    local {
        isEnabled = true
        directory = File(rootDir, ".gradle/build-cache")
        // 缓存条目在 CI 里占空间，但换来的时间收益更大。
        removeUnusedEntriesAfterDays = 14
    }
}

include(":app")
include(":dragonbones")
project(":dragonbones").projectDir = file("avator/dragonbones")
include(":terminal")
include(":mnn")
project(":mnn").projectDir = file("llm/mnn")
include(":llama")
project(":llama").projectDir = file("llm/llama")
include(":mmd")
project(":mmd").projectDir = file("avator/mmd")
include(":fbx")
project(":fbx").projectDir = file("avator/fbx")
include(":showerclient")
include(":quickjs")
