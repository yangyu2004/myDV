package com.github.mytv.dv.network

/** Returns an unescaped signature; the request builder applies URL encoding once. */
fun interface RequestSigner {
    fun sign(method: String, queryParameters: Map<String, String>): String
}
