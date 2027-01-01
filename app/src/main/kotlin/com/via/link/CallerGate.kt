package com.via.link

import android.content.Context
import android.os.Binder
import com.via.link.ipc.Signers

/**
 * The only way to Via Link's services. Every binder must call [enforce] first in onTransact, which covers every method
 * including ones that are added later. CallerGateTest checks that.
 */
internal class CallerGate(context: Context) {
    private val packages = context.packageManager
    private val ownPackage = context.packageName

    /** Who is calling comes from Android, and must be asked on the thread that received the call. */
    fun enforce() {
        if (!isAllowed(Binder.getCallingUid())) throw SecurityException("Not signed with the same key as Via Link")
    }

    /** Apps can share a UID, and Android can't tell which of them is calling, so all of them must have the same key. */
    fun isAllowed(uid: Int): Boolean {
        val callers = packages.getPackagesForUid(uid)
        return !callers.isNullOrEmpty() && callers.all { Signers.same(packages, it, ownPackage) }
    }
}
