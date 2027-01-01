package com.via.link.ipc;

import android.os.ParcelFileDescriptor;

/**
 * Implemented by the client. Via Link also uses it to notice that the client has died.
 * Never change, remove or renumber a method. Only add new ones with the next number.
 */
oneway interface IViaCallback {
    void onStatus(int status, int reason) = 0;
    void onReply(in ParcelFileDescriptor reply) = 1;
    void onFailed(int reason) = 2;
}
