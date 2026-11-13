package com.github.mytv.dv.network

/** Only safe status identifiers are retained; response bodies and signed URLs are excluded. */
sealed class ApiException(message: String) : Exception(message) {
    class Http(val statusCode: Int) : ApiException("HTTP $statusCode")
    class Business(val statusCode: Int) : ApiException("API status $statusCode")
    class InvalidResponse : ApiException("Invalid API response")
    class Network : ApiException("Network request failed")
    class LoginRequired : ApiException("Login required")
    class VerificationRequired : ApiException("Upstream verification required")
}
