package com.via.link.ipc;

/**
 * Entry point. Each service has its own interface and version, so a new service never changes an existing one.
 * Never change, remove or renumber a method. Only add new ones with the next number.
 */
interface IViaLink {
    int getVersion() = 0;

    /** Returns the service's own interface, or null if this Via Link doesn't have that service. */
    IBinder getService(String name, int clientVersion) = 1;
}
