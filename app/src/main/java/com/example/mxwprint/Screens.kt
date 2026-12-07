package com.example.mxwprint

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
private fun Page(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        content()
    }
}

@Composable
private fun CardBox(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

// ---------------- Принтер ----------------
@Composable
fun PrinterScreen(s: AppState, onConnect: () -> Unit) {
    val clip = LocalClipboardManager.current
    Page(tr("Принтер", "Printer")) {
        CardBox {
            Text(
                if (s.connected) tr("MXW01 подключён", "MXW01 connected") else tr("Не подключено", "Not connected"),
                style = MaterialTheme.typography.titleMedium,
            )
            if (s.connected && s.battery >= 0) Text("🔋 ${s.battery}%")
            if (s.connecting) LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!s.connected) {
                    Button(onClick = onConnect, enabled = !s.connecting) { Text(tr("Подключить", "Connect")) }
                } else {
                    OutlinedButton(onClick = { s.disconnect() }) { Text(tr("Отключить", "Disconnect")) }
                    OutlinedButton(onClick = { s.checkStatus() }) { Text(tr("Статус", "Status")) }
                }
            }
            Text(
                tr("Включите принтер и закройте приложение Fun Print — оно держит соединение.",
                    "Turn the printer on and close the Fun Print app — it holds the connection."),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        CardBox {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Журнал", "Log"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { clip.setText(AnnotatedString(s.logs.joinToString("\n"))) }) {
                    Text(tr("Копировать", "Copy"))
                }
            }
            Text(
                if (s.logs.isEmpty()) "—" else s.logs.takeLast(25).joinToString("\n"),
                fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 13.sp,
            )
        }
    }
}

// ---------------- Фото ----------------
@Composable
fun PhotoScreen(s: AppState, pick: () -> Unit) {
    Page(tr("Фото", "Photo")) {
        Button(onClick = pick) { Text(tr("Выбрать изображение", "Choose image")) }
        s.image?.let { bmp ->
            Image(bmp.asImageBitmap(), null, Modifier.fillMaxWidth().heightIn(max = 320.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { s.printImage() }) { Text(tr("Печать", "Print")) }
                OutlinedButton(onClick = { s.runOcr() }, enabled = !s.ocrBusy) {
                    Text(if (s.ocrBusy) tr("Распознаю…", "Recognizing…") else tr("Распознать текст", "Recognize text"))
                }
            }
            if (s.ocrBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

// ---------------- Текст ----------------
@Composable
fun TextScreen(s: AppState) {
    Page(tr("Текст", "Text")) {
        OutlinedTextField(
            value = s.text, onValueChange = { s.text = it },
            modifier = Modifier.fillMaxWidth(), minLines = 6,
            label = { Text(tr("Текст для печати", "Text to print")) },
        )
        Text(tr("Размер шрифта: ${s.fontSize.toInt()}", "Font size: ${s.fontSize.toInt()}"))
        Slider(s.fontSize, { s.fontSize = it }, valueRange = 16f..72f)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { s.printText() }) { Text(tr("Печать", "Print")) }
            OutlinedButton(onClick = { s.text = "" }) { Text(tr("Очистить", "Clear")) }
        }
    }
}

// ---------------- Файлы ----------------
@Composable
fun FilesScreen(s: AppState, pick: () -> Unit) {
    Page(tr("Файлы", "Files")) {
        Button(onClick = pick) { Text(tr("Выбрать файл", "Choose file")) }
        Text(
            tr("Поддерживаются: PDF, DOCX, ODT, TXT и другие текстовые файлы, изображения.",
                "Supported: PDF, DOCX, ODT, TXT and other text files, images."),
            style = MaterialTheme.typography.bodySmall,
        )
        if (s.docLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
        s.doc?.let { d ->
            CardBox {
                Text(d.name, style = MaterialTheme.typography.titleMedium)
                when (d.kind) {
                    Kind.PDF -> {
                        Text(tr("Страниц: ${d.pages}", "Pages: ${d.pages}"))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                s.from, { s.from = it.filter(Char::isDigit) }, Modifier.weight(1f),
                                label = { Text(tr("С", "From")) }, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            )
                            OutlinedTextField(
                                s.to, { s.to = it.filter(Char::isDigit) }, Modifier.weight(1f),
                                label = { Text(tr("По", "To")) }, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            )
                        }
                    }
                    Kind.TEXT -> Text(
                        (d.text ?: "").take(300).ifBlank { tr("(пусто)", "(empty)") },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Kind.IMAGE -> d.bitmap?.let {
                        Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().heightIn(max = 240.dp))
                    }
                }
                Button(onClick = { s.printDoc() }) { Text(tr("Печать", "Print")) }
            }
        }
    }
}

// ---------------- Настройки ----------------
@Composable
fun SettingsScreen(s: AppState) {
    Page(tr("Опции", "Options")) {
        CardBox {
            Text(tr("Язык", "Language"), style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = L.lang == "ru", onClick = { L.lang = "ru"; s.save() }, label = { Text("Русский") })
                FilterChip(selected = L.lang == "en", onClick = { L.lang = "en"; s.save() }, label = { Text("English") })
            }
        }
        CardBox {
            Text(tr("Печать", "Printing"), style = MaterialTheme.typography.titleMedium)
            Text(tr("Плотность: ${s.intensity.toInt()}", "Density: ${s.intensity.toInt()}"))
            Slider(s.intensity, { s.intensity = it }, onValueChangeFinished = { s.save() }, valueRange = 1f..100f)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Отправлять плотность принтеру", "Send density to printer"), Modifier.weight(1f))
                Switch(s.sendIntensity, { s.sendIntensity = it; s.save() })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Повернуть на 180° (если печатает вверх ногами)", "Rotate 180° (if printed upside down)"), Modifier.weight(1f))
                Switch(s.rotate, { s.rotate = it; s.save() })
            }
        }
    }
}
