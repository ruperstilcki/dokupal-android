package com.example.dokuflow.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Timestamp used in generated file names, e.g. "2026-12-03 10.30" (no ':' which some file systems reject). */
fun outputTimestamp(now: Date = Date()): String =
    SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.ROOT).format(now)
