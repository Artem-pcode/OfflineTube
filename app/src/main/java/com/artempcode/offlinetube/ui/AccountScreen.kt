@file:OptIn(ExperimentalMaterial3Api::class)

package com.artempcode.offlinetube.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.artempcode.offlinetube.util.Cookies

@Composable
fun AccountScreen(vm: AppViewModel) {
    val loggedIn by vm.loggedIn.collectAsState()
    val list by vm.accountPlaylists.collectAsState()
    val loading by vm.accountLoading.collectAsState()
    val error by vm.accountError.collectAsState()
    val lib by vm.library.collectAsState()
    val ctx = LocalContext.current
    var importMsg by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching { ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.readText() }.getOrNull()
            importMsg = if (text != null && vm.importCookies(text)) null else "Это не похоже на cookies.txt от youtube.com"
        }
    }

    LaunchedEffect(loggedIn) { if (loggedIn && list.isEmpty()) vm.loadAccountPlaylists() }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Аккаунт YouTube") }, actions = {
            if (loggedIn) {
                IconButton(onClick = { vm.loadAccountPlaylists() }) { Icon(Icons.Default.Refresh, "Обновить список") }
                IconButton(onClick = { vm.logout() }) { Icon(Icons.AutoMirrored.Filled.Logout, "Выйти") }
            }
        })
    }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item { SyncBanner(vm) }
            item { SyncLog(vm) }
            if (!loggedIn) item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Войдите, чтобы скачивать свои, в том числе приватные, плейлисты и «Понравившиеся».",
                        style = MaterialTheme.typography.bodyLarge)
                    Text("Вход происходит на странице Google. Приложение не видит пароль — оно сохраняет только cookies сессии YouTube " +
                        "в закрытом хранилище приложения и передаёт их yt-dlp.", style = MaterialTheme.typography.bodySmall)
                    Button(onClick = { vm.open(Screen.Login) }, Modifier.fillMaxWidth()) { Text("Войти через Google") }
                    OutlinedButton(onClick = { picker.launch(arrayOf("text/plain", "*/*")) }, Modifier.fillMaxWidth()) {
                        Text("Импортировать cookies.txt")
                    }
                    importMsg?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            } else {
                item {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.addAllAccountPlaylists() }, enabled = list.isNotEmpty()) { Text("Скачать все плейлисты") }
                    }
                    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                    error?.let {
                        Text("Не удалось получить список: $it", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
                    }
                }
                items(list, key = { it.id }) { p ->
                    val added = lib.playlists.any { it.id == p.id }
                    ListItem(
                        headlineContent = { Text(p.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(p.id, maxLines = 1) },
                        trailingContent = {
                            if (added) Icon(Icons.Default.CheckCircle, "Добавлен", tint = MaterialTheme.colorScheme.primary)
                            else FilledTonalButton(onClick = { vm.addPlaylist(p, fromAccount = true) }) { Text("Скачать") }
                        },
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

/** Вход через Google во встроенном браузере. По успеху забираем cookies и отдаём их yt-dlp. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
    var status by remember { mutableStateOf("Откройте вход и авторизуйтесь…") }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Вход в Google") }, navigationIcon = {
            IconButton(onClick = { vm.open(Screen.Account) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
        })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Text(status, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
            AndroidView(modifier = Modifier.weight(1f).fillMaxWidth(), factory = {
                WebView(it).apply {
                    // Google блокирует вход во "встроенных" WebView — убираем маркеры WebView из User-Agent
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.userAgentString = settings.userAgentString
                        .replace("; wv", "").replace(Regex("Version/\\d+\\.\\d+\\s"), "")
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                            status = "Загрузка…"
                        }
                        override fun onPageFinished(view: WebView?, url: String?) {
                            status = "Авторизуйтесь в аккаунте Google"
                            val host = android.net.Uri.parse(url ?: "").host ?: return
                            if (host.endsWith("youtube.com") && Cookies.webViewLoggedIn()) {
                                val n = Cookies.exportFromWebView(ctx)
                                if (n > 0) {
                                    Cookies.wipeWebView()      // чтобы YouTube не ротировал куки, которые теперь у yt-dlp
                                    vm.onLoginSuccess()
                                }
                            }
                        }
                    }
                    loadUrl("https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2F")
                }
            }, onRelease = { it.destroy() })
        }
    }
}
