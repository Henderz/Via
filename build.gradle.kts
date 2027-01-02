// Same versions as Vox, so that it can always read the client library
plugins {
    id("com.android.application") version "9.1.1" apply false
    id("com.android.library") version "9.1.1" apply false
    id("org.jetbrains.kotlin.android") version "2.4.0" apply false // only sets the Kotlin version, AGP 9 has Kotlin built in
}
