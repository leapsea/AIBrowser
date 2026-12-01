package com.leapsea.aibrowser.core

sealed class AppError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidInput(message: String) : AppError(message)
    class Subscription(message: String, cause: Throwable? = null) : AppError(message, cause)
    class Signature(message: String, cause: Throwable? = null) : AppError(message, cause)
    class Storage(message: String, cause: Throwable? = null) : AppError(message, cause)
    class Execution(message: String, cause: Throwable? = null) : AppError(message, cause)
}

