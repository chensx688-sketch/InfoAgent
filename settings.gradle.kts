pluginManagement {
    repositories {
        // 默认官方源，保证 GitHub CI 可解析；本地网络差时用 -PcnMirror=1 打开国内镜像
        if (gradle.startParameter.projectProperties["cnMirror"] == "1") {
            maven("https://maven.aliyun.com/repository/google")
            maven("https://maven.aliyun.com/repository/gradle-plugin")
            maven("https://maven.aliyun.com/repository/public")
        }
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (gradle.startParameter.projectProperties["cnMirror"] == "1") {
            maven("https://maven.aliyun.com/repository/google")
            maven("https://maven.aliyun.com/repository/public")
        }
        // The large Robolectric runtime is fetched by Gradle before any tests start.
        if (System.getenv("GITHUB_ACTIONS") == "true") {
            maven("https://maven-central.storage-download.googleapis.com/maven2") {
                content { includeGroup("org.robolectric") }
            }
        }
        google()
        mavenCentral()
    }
}
rootProject.name = "InfoAgent"
include(":app")