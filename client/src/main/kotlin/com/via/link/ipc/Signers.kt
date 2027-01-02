package com.via.link.ipc

import android.annotation.TargetApi
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build

/** Compares the keys that installed apps are signed with, as reported by Android. */
@TargetApi(Build.VERSION_CODES.P)
object Signers {
    /** The current signers, not earlier ones from a key rotation. Empty if the app isn't installed or visible. */
    fun of(packages: PackageManager, packageName: String): Set<Signature> = try {
        packages.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            .signingInfo?.apkContentsSigners?.toSet().orEmpty()
    } catch (_: PackageManager.NameNotFoundException) {
        emptySet()
    }

    fun same(packages: PackageManager, packageA: String, packageB: String): Boolean {
        val a = of(packages, packageA)
        return a.isNotEmpty() && a == of(packages, packageB)
    }
}
