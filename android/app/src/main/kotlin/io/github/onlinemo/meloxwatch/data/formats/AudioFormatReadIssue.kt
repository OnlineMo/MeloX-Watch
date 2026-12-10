package io.github.onlinemo.meloxwatch.data.formats

import io.github.onlinemo.meloxwatch.data.codec.CodecReadException
import io.github.onlinemo.meloxwatch.data.codec.CodecReadIssue
import io.github.onlinemo.meloxwatch.data.local.SourceReadException
import io.github.onlinemo.meloxwatch.data.local.SourceReadIssue

enum class AudioFormatReadIssue { UNIDENTIFIED, MALFORMED, VERSION, ENCODING, PARAMETERS, INPUT_LIMIT, LOW_POWER }

/** 只投影有界原因链中的结构化错误，不展示异常文字、文件名或 provider 信息。 */
internal fun audioFormatReadIssue(error: Throwable): AudioFormatReadIssue? {
    var current: Throwable? = error
    var fallback: AudioFormatReadIssue? = null
    repeat(8) {
        val cause = current ?: return fallback
        if (cause is CodecReadException) return when (cause.issue) {
            CodecReadIssue.INVALID_CONTAINER -> AudioFormatReadIssue.MALFORMED
            CodecReadIssue.UNSUPPORTED_VERSION -> AudioFormatReadIssue.VERSION
            CodecReadIssue.UNSUPPORTED_ENCODING -> AudioFormatReadIssue.ENCODING
            CodecReadIssue.UNSUPPORTED_RATE, CodecReadIssue.UNSUPPORTED_CHANNELS -> AudioFormatReadIssue.PARAMETERS
            CodecReadIssue.RESOURCE_LIMIT -> AudioFormatReadIssue.INPUT_LIMIT
            CodecReadIssue.LOW_POWER_RESTRICTED -> AudioFormatReadIssue.LOW_POWER
            CodecReadIssue.UNKNOWN_LENGTH, CodecReadIssue.SOURCE_CHANGED -> null
        }
        if (cause is SourceReadException && cause.issue == SourceReadIssue.UNSUPPORTED_FORMAT) fallback = AudioFormatReadIssue.UNIDENTIFIED
        current = cause.cause?.takeUnless { it === cause }
    }
    return fallback
}
