package com.via.link.ipc;

import android.os.ParcelFileDescriptor;
import com.via.link.ipc.IViaCallback;

/**
 * Service "llm". Text goes through pipes, because Android limits a normal call to about 1 MB.
 * Never change, remove or renumber a method. Only add new ones with the next number.
 */
interface ILlmService {
    int getVersion() = 0;
    oneway void status(String callId, IViaCallback callback) = 1;
    oneway void chat(String callId, in ParcelFileDescriptor request, IViaCallback callback) = 2;
    oneway void cancel(String callId) = 3;
}
