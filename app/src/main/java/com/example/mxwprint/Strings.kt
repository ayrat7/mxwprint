package com.example.mxwprint

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Текущий язык интерфейса. Чтение внутри Compose автоматически вызывает перерисовку. */
object L {
    var lang by mutableStateOf("ru")
}

fun tr(ru: String, en: String): String = if (L.lang == "ru") ru else en
