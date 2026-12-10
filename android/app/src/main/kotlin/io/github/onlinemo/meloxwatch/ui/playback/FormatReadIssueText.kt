package io.github.onlinemo.meloxwatch.ui.playback

import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.formats.AudioFormatReadIssue

internal fun formatReadIssueText(issue: AudioFormatReadIssue): Int = when (issue) {
    AudioFormatReadIssue.UNIDENTIFIED -> R.string.formats_error_unidentified
    AudioFormatReadIssue.MALFORMED -> R.string.formats_error_malformed
    AudioFormatReadIssue.VERSION -> R.string.formats_error_container
    AudioFormatReadIssue.ENCODING -> R.string.formats_error_encoding
    AudioFormatReadIssue.PARAMETERS -> R.string.formats_error_parameters
    AudioFormatReadIssue.INPUT_LIMIT -> R.string.formats_error_input_limit
    AudioFormatReadIssue.LOW_POWER -> R.string.formats_error_low_power
}
