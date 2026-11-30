import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// 本机签名配置（local.properties 不提交 VCS）；缺失时 release 包不签名
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) FileInputStream(f).use { load(it) }
}
val releaseStore = localProps.getProperty("RELEASE_STORE_FILE")
val hasReleaseKeystore = releaseStore != null && file(releaseStore).exists()

android {
    namespace = "com.infoagent"
    compileSdk = 35

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = file(releaseStore!!)
                storePassword = localProps.getProperty("RELEASE_STORE_PASSWORD")
                keyAlias = localProps.getProperty("RELEASE_KEY_ALIAS")
                keyPassword = localProps.getProperty("RELEASE_KEY_PASSWORD")
            }
        }
    }

    defaultConfig {
        applicationId = "com.infoagent"
        minSdk = 26
        targetSdk = 35
        versionCode = 46
        versionName = "1.78"
        vectorDrawables { useSupportLibrary = true }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            // D5：不返回默认值，避免「框架调用没接线」被静默掩盖
            isReturnDefaultValues = false
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseKeystore) signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.security.crypto)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.okhttp)
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.okhttp.mockwebserver)
}

ksp {
    // Room 导出 schema，供迁移链测试与 CI 契约校验
    arg("room.schemaLocation", "$projectDir/schemas")
}

/**
 * 迁移快照喂给单测。
 *
 * 导出的 schema 在 app/schemas/<db 全名>/N.json，而迁移测试按 `schemas/N.json`
 * 从 classpath 读；以前只手工拷了 1/2/3/5 四份进 src/test/resources，
 * 于是 4、6~12 单独起库一次都没测过（看起来像「schema 只有三个」）。
 * 这里在构建时自动同步全部快照，新增一档迁移不需要任何手工步骤。
 */
val syncTestSchemas = tasks.register<Copy>("syncTestSchemas") {
    from("$projectDir/schemas/com.infoagent.data.db.InfoAgentDatabase")
    include("*.json")
    into(layout.buildDirectory.dir("generated/test-schemas/schemas"))
}

android {
    sourceSets.getByName("test") {
        resources.srcDir(layout.buildDirectory.dir("generated/test-schemas"))
    }
}

tasks.matching { it.name.startsWith("processDebugUnitTestJavaRes") || it.name.startsWith("processReleaseUnitTestJavaRes") }
    .configureEach { dependsOn(syncTestSchemas) }












