package com.mango.core.security.e2ee

/** Client-only OpenMLS. Request/result contain private keys: never log or upload them. */
object MlsBridge {
    init { System.loadLibrary("mango_e2ee") }
    @JvmStatic external fun transition(request: String): String
}
