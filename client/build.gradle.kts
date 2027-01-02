import com.android.build.api.artifact.SingleArtifact

plugins {
    id("com.android.library")
}

android {
    namespace = "com.via.link.client"
    compileSdk = 36

    defaultConfig {
        minSdk = 21 // same as Vox. Below Android 12 the library only reports that Via Link is unsupported
    }

    buildFeatures {
        aidl = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions.unitTests.isIncludeAndroidResources = true

    lint {
        abortOnError = true
        warningsAsErrors = true
        // versions are the same as in Vox, and RequiresApi would need another dependency
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable", "UseRequiresApi")
    }
}

val checkNoLogging = tasks.register<CheckNoLogging>("checkNoLogging") {
    sources.from(fileTree("src/main") { include("**/*.kt", "**/*.java") })
}
tasks.named("preBuild") { dependsOn(checkNoLogging) }

// The library must not bring any permission into the apps that use it
androidComponents.onVariants { variant ->
    val name = variant.name.replaceFirstChar { it.uppercase() }
    val check = tasks.register<CheckPermissions>("check${name}Permissions") {
        mergedManifest = variant.artifacts.get(SingleArtifact.MERGED_MANIFEST)
        allowed = emptySet<String>()
    }
    tasks.matching { it.name == "assemble$name" || it.name == "check" }.configureEach { dependsOn(check) }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
}
