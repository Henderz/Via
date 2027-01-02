import com.android.build.api.artifact.SingleArtifact

plugins {
    id("com.android.application")
}

android {
    namespace = "com.via.link.testclient"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.via.link.testclient"
        minSdk = 31
        targetSdk = 36
        versionCode = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toInt() ?: 1
        versionName = "1.0.$versionCode"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        // Set by the build workflow from the repository secrets. Without it, release builds are unsigned
        create("release") {
            storeFile = providers.environmentVariable("KEYSTORE_FILE").orNull?.let { file(it) }
            storePassword = providers.environmentVariable("KEYSTORE_PASSWORD").orNull
            keyAlias = providers.environmentVariable("KEY_ALIAS").orNull
            keyPassword = providers.environmentVariable("KEY_PASSWORD").orNull
        }
    }

    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile != null }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        // versions are the same as in Vox, see CLAUDE.md for targetSdk. LabelFor doesn't allow a label and an example at once
        disable += setOf("OldTargetApi", "LabelFor", "GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable")
    }
}

val checkNoLogging = tasks.register<CheckNoLogging>("checkNoLogging") {
    sources.from(fileTree("src/main") { include("**/*.kt", "**/*.java") })
}
tasks.named("preBuild") { dependsOn(checkNoLogging) }

androidComponents.onVariants { variant ->
    val name = variant.name.replaceFirstChar { it.uppercase() }
    val check = tasks.register<CheckPermissions>("check${name}Permissions") {
        mergedManifest = variant.artifacts.get(SingleArtifact.MERGED_MANIFEST)
        allowed = emptySet<String>()
    }
    tasks.matching { it.name == "assemble$name" || it.name == "check" }.configureEach { dependsOn(check) }
}

dependencies {
    implementation(project(":client"))

    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("junit:junit:4.13.2")
}
