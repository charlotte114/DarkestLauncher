import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 只有打包工作流传入 -PgithubBuild。源码压缩包和本地 IDE 也可直接构建。
val githubBuild = providers.gradleProperty("githubBuild").isPresent
val ref = if (githubBuild) requireNotNull(System.getenv("GITHUB_REF")) else ""
val releaseTag = ref.takeIf { it.startsWith("refs/tags/") }
val preview = githubBuild && releaseTag == null
val upstreamUpdates = !githubBuild || (!preview && System.getenv("GITHUB_REPOSITORY") == "charlotte114/DarkestLauncher")
val versionPattern = Regex("""([1-9]\d{0,3})\.(0|[1-9]\d{0,2})(?:\.(0|[1-9]\d{0,2}))?""")
// fork 可能没有上游标签。只在预览构建中查找当前提交可达的正式版本。
val latestTag = if (preview) {
    providers.exec {
        commandLine("git", "tag", "--merged", "HEAD", "--sort=-version:refname", "--list", "v[0-9]*")
    }.standardOutput.asText.get().lineSequence().map { it.removePrefix("v") }.firstOrNull(versionPattern::matches)
} else null
val baseVersion = releaseTag?.removePrefix("refs/tags/v") ?: latestTag
    ?: providers.gradleProperty("launcherVersion").orNull
    ?: rootProject.file("CHANGELOG.md").useLines { lines ->
        lines.filter { it.startsWith("## ") }.map { it.removePrefix("## ").trim() }.first(versionPattern::matches)
    }
val versionParts = requireNotNull(versionPattern.matchEntire(baseVersion)) { "版本号应为 X.Y 或 X.Y.Z" }.groupValues
val releaseCode = versionParts[1].toInt() * 1_000_000L + versionParts[2].toInt() * 1_000 +
    versionParts[3].ifEmpty { "0" }.toInt()
require(releaseCode <= 2_100_000_000) { "版本号超出 Android 版本码上限" }
val runNumber = if (githubBuild) System.getenv("GITHUB_RUN_NUMBER").toInt() else 0
val run = if (githubBuild) "$runNumber.${System.getenv("GITHUB_RUN_ATTEMPT").toInt()}" else ""
val launcherVersion = if (preview) "$baseVersion-ci.$run" else baseVersion
val commit = if (githubBuild) System.getenv("GITHUB_SHA").take(10) else ""
val runUrl = if (githubBuild) {
    "https://github.com/${System.getenv("GITHUB_REPOSITORY")}/actions/runs/${System.getenv("GITHUB_RUN_ID").toLong()}"
} else ""
val buildTime = if (githubBuild) {
    ZonedDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm"))
} else ""

// 签名口令不写进仓库：放在 keystore.properties（.gitignore 里），没有这个文件就出未签名的包
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.isFile) {
        keystorePropsFile.inputStream().use { stream -> load(stream) }
    }
}

android {
    namespace = "moe.ddlauncher"
    compileSdk = 36
    ndkVersion = "27.2.12479018"
    externalNativeBuild {
        ndkBuild { path = file("src/main/jni/Android.mk") }
    }

    defaultConfig {
        // 独立包名：可以和原版游戏共存；数据目录也跟着换成这个包名
        applicationId = if (preview) "com.darkestdungeon.launcher.ci" else "com.darkestdungeon.launcher"
        manifestPlaceholders["appLabel"] = if (preview) "Darkest CI" else "@string/app_name"
        minSdk = 26
        targetSdk = 36
        versionCode = if (preview) runNumber else releaseCode.toInt()
        versionName = "2.2.1" // 供第三方工具识别移植运行时，与启动器版本分开
        buildConfigField("boolean", "IS_PREVIEW", preview.toString())
        buildConfigField("boolean", "UPSTREAM_UPDATES", upstreamUpdates.toString())
        buildConfigField("String", "LAUNCHER_VERSION", "\"$launcherVersion\"")
        buildConfigField("String", "BUILD_RUN", "\"$run\"")
        buildConfigField("String", "BUILD_COMMIT", "\"$commit\"")
        buildConfigField("String", "BUILD_TIME_UTC", "\"$buildTime\"")
        buildConfigField("String", "BUILD_URL", "\"$runUrl\"")
        // 游戏运行库和 NSO 均仅有 arm64 版本。
        externalNativeBuild { ndkBuild { abiFilters += "arm64-v8a" } }
    }

    signingConfigs {
        if (keystorePropsFile.isFile) {
            create("local") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (keystorePropsFile.isFile) signingConfig = signingConfigs.getByName("local")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // 单测默认用 mockable android.jar，org.json 会抛 "not mocked"；测试显式使用真实 org.json（不进 APK）
    testImplementation("org.json:json:20200518")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.compose.ui:ui:1.10.3")
    implementation("androidx.compose.ui:ui-graphics:1.10.3")
    implementation("androidx.compose.foundation:foundation:1.10.3")
    implementation("androidx.compose.material3:material3:1.3.1")
    debugImplementation("androidx.compose.ui:ui-tooling:1.10.3")

    // 工坊下载（vendored: steam-protocol / workshop-core, Apache-2.0, Apricityx/WorkshopAndroidDownloader）
    implementation(project(":workshop-core"))
    implementation(platform("com.squareup.okhttp3:okhttp-bom:5.3.2"))
    implementation("com.squareup.okhttp3:okhttp")
    implementation("io.coil-kt:coil-compose:2.7.0")

    // Steam 的 chunk 有 VZstd（zstd）压缩的，workshop-core 里是 compileOnly 声明（桌面探针用），
    // App 侧必须自己带上 —— 而且只能取 @aar（带 Android 原生 .so），
    // 普通 jar 里的 linux/mac 原生库在 Android 上加载不了，会 NoClassDefFoundError: Zstd。
    implementation("com.github.luben:zstd-jni:1.5.6-9@aar")
}
