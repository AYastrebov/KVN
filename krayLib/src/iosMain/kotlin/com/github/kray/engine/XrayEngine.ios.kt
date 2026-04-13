package com.github.kray.engine

import libxray.LibXrayRunXray
import libxray.LibXrayStopXray
import libxray.LibXraySetTunFd
import libxray.LibXrayPing
import libxray.LibXrayXrayVersion

/**
 * iOS implementation — delegates to the LibXray XCFramework via cinterop.
 *
 * The gomobile-generated ObjC framework exposes global functions prefixed with `LibXray`:
 *   - LibXrayRunXray(base64: String) -> String
 *   - LibXrayStopXray() -> String
 *   - LibXraySetTunFd(fd: Int64)
 *   - LibXrayPing(base64: String) -> String
 *   - LibXrayXrayVersion() -> String
 */
public actual object XrayEngine {

    public actual fun run(config: String): String {
        return LibXrayRunXray(config) ?: ""
    }

    public actual fun stop(): String {
        return LibXrayStopXray() ?: ""
    }

    public actual fun setTunFd(fd: Long) {
        LibXraySetTunFd(fd)
    }

    public actual fun ping(config: String): String {
        return LibXrayPing(config) ?: ""
    }

    public actual fun version(): String {
        return LibXrayXrayVersion() ?: ""
    }
}
