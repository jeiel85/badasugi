import java.io.FileInputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Properties
import com.android.build.api.variant.BuildConfigField

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// ───────────── 버전: -Pbadasugi.version=x.y.z (기본 0.9.11) ─────────────
// versionCode = major*10000 + minor*100 + patch — 앱 안 AppVersion.codeOf 와 같은 식
val appVersionName: String = (findProperty("badasugi.version") as String?)?.trim()?.removePrefix("v") ?: "0.9.11"
val appVersionCode: Int = run {
    val parts = appVersionName.split('.', '-', '+').take(3).map { it.toIntOrNull() ?: error("버전 형식이 x.y.z 가 아니에요: $appVersionName") }
    require(parts.size == 3) { "버전 형식이 x.y.z 가 아니에요: $appVersionName" }
    require(parts[1] in 0..99 && parts[2] in 0..99) { "minor · patch 는 0~99 여야 해요: $appVersionName" }
    parts[0] * 10000 + parts[1] * 100 + parts[2]
}

// ───────────── 서명: 채널마다 다른 키 (환경 변수 → properties 파일) ─────────────
class ChannelSigning(private val prefix: String, propsFile: File) {
    private val props = Properties().apply {
        if (propsFile.isFile) FileInputStream(propsFile).use { load(it) }
    }
    private fun value(key: String): String? =
        System.getenv("${prefix}_$key")?.takeIf { it.isNotBlank() } ?: props.getProperty("${prefix}_$key")?.takeIf { it.isNotBlank() }

    val storeFile: File? = value("STORE_FILE")?.let { path -> File(path).let { if (it.isAbsolute) it else propsFile.parentFile.resolve(path) } }
    val storePassword: String? = value("STORE_PASSWORD")
    val keyAlias: String? = value("KEY_ALIAS")
    val keyPassword: String? = value("KEY_PASSWORD")
    val complete: Boolean get() = storeFile?.isFile == true && storePassword != null && keyAlias != null && keyPassword != null
}

val githubSigning = ChannelSigning("BADASUGI_RELEASE", rootProject.file("release-signing.properties"))
val playSigning = ChannelSigning("BADASUGI_PLAY_UPLOAD", rootProject.file("play-upload-signing.properties"))

// ───────────── whisper.cpp 소스: 고정 태그 + SHA-256 확인 후 한 번만 받는다 ─────────────
val whisperVersion = "1.7.6"
val whisperSha256 = "166140e9a6d8a36f787a2bd77f8f44dd64874f12dd8359ff7c1f4f9acb86202e"
val whisperCache = rootProject.layout.projectDirectory.dir(".cache/whisper")
val whisperArchive = whisperCache.file("whisper.cpp-$whisperVersion.tar.gz")
val whisperSrcRoot = whisperCache.dir("src")
val whisperSrcDir = whisperSrcRoot.dir("whisper.cpp-$whisperVersion")

fun sha256Of(f: File): String = MessageDigest.getInstance("SHA-256").let { md ->
    f.inputStream().use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
    }
    md.digest().joinToString("") { "%02x".format(it) }
}

val downloadWhisper = tasks.register("downloadWhisper") {
    description = "whisper.cpp v$whisperVersion 소스를 받고 SHA-256 을 확인한다"
    val out = whisperArchive.asFile
    outputs.file(out)
    onlyIf { !(out.isFile && sha256Of(out) == whisperSha256) }
    doLast {
        out.parentFile.mkdirs()
        val tmp = File(out.parentFile, out.name + ".part")
        URI("https://github.com/ggml-org/whisper.cpp/archive/refs/tags/v$whisperVersion.tar.gz").toURL().openStream().use { input ->
            tmp.outputStream().use { input.copyTo(it) }
        }
        val got = sha256Of(tmp)
        if (got != whisperSha256) {
            tmp.delete()
            throw GradleException("whisper.cpp 소스의 SHA-256 이 달라요: $got")
        }
        if (out.exists()) out.delete()
        if (!tmp.renameTo(out)) throw GradleException("whisper.cpp 소스를 저장하지 못했어요")
    }
}

val unpackWhisper = tasks.register<Sync>("unpackWhisper") {
    dependsOn(downloadWhisper)
    from(tarTree(resources.gzip(whisperArchive.asFile)))
    into(whisperSrcRoot)
}

tasks.named("preBuild") { dependsOn(unpackWhisper) }

android {
    namespace = "com.jeiel85.badasugi"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.jeiel85.badasugi"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName

        ndk {
            // 실제 휴대폰(arm64) + 에뮬레이터(x86_64)
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                // 디버그 빌드도 whisper 는 최적화해서 — -O0 이면 받아 적기가 수십 배 느리다
                arguments += listOf(
                    "-DWHISPER_SRC_DIR=${whisperSrcDir.asFile.absolutePath.replace('\\', '/')}",
                    "-DCMAKE_BUILD_TYPE=Release",
                    "-DANDROID_STL=c++_static",
                )
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        if (githubSigning.complete) {
            create("github") {
                storeFile = githubSigning.storeFile
                storePassword = githubSigning.storePassword
                keyAlias = githubSigning.keyAlias
                keyPassword = githubSigning.keyPassword
            }
        }
        if (playSigning.complete) {
            create("play") {
                storeFile = playSigning.storeFile
                storePassword = playSigning.storePassword
                keyAlias = playSigning.keyAlias
                keyPassword = playSigning.keyPassword
            }
        }
    }

    flavorDimensions += "channel"
    productFlavors {
        create("github") {
            dimension = "channel"
            if (githubSigning.complete) signingConfig = signingConfigs.getByName("github")
        }
        create("play") {
            dimension = "channel"
            if (playSigning.complete) signingConfig = signingConfigs.getByName("play")
        }
    }

    buildTypes {
        debug {
            // 디버그는 채널 서명 대신 기본 디버그 키
            signingConfig = signingConfigs.getByName("debug")
            // 시험판을 깔린 정식판 옆에 나란히: -Pbadasugi.debugSuffix=.redesign (주지 않으면 그대로)
            (findProperty("badasugi.debugSuffix") as String?)?.trim()?.takeIf { it.isNotEmpty() }?.let {
                applicationIdSuffix = if (it.startsWith(".")) it else ".$it"
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

androidComponents {
    onVariants { variant ->
        val github = variant.productFlavors.any { it.second == "github" }
        variant.buildConfigFields.put("CHANNEL", BuildConfigField("String", "\"${if (github) "github" else "play"}\"", "배포 채널"))
        if (github) {
            variant.buildConfigFields.put("UPDATE_REPO", BuildConfigField("String", "\"jeiel85/badasugi\"", "업데이트를 받는 GitHub 저장소"))
            variant.buildConfigFields.put("UPDATE_ASSET_PREFIX", BuildConfigField("String", "\"badasugi-android-\"", "릴리스 APK 파일 이름 앞부분"))
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
