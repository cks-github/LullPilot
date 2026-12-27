package com.example.snoo.remote

open class SnooException(
    message: String,
    val requiresReauth: Boolean = false,
    cause: Throwable? = null,
) : Exception(message, cause)

class SnooAuthException(
    message: String,
    requiresReauth: Boolean = true,
    cause: Throwable? = null,
) : SnooException(message, requiresReauth = requiresReauth, cause = cause)

class SnooNetworkException(
    message: String,
    cause: Throwable? = null,
) : SnooException(message, requiresReauth = false, cause = cause)

class SnooCommandException(
    message: String,
    requiresReauth: Boolean = false,
    cause: Throwable? = null,
) : SnooException(message, requiresReauth = requiresReauth, cause = cause)
