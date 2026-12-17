package org.vekendian.prism.ui.screens

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.viewinterop.AndroidView

private const val LOCAL_URL_PREFIX = "file:///android_asset/"

/**
 * The bundled, offline tutorial. The HTML lives in assets/learn.html and has
 * no external resources; the only script that runs is the inline theme hook
 * below, which pushes the app's current Material You palette into CSS
 * variables so the page matches the rest of the app (the window theme itself
 * is always light).
 */
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LearnScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val dark = colorScheme.surface.luminance() < 0.5f

    val themeScript = buildThemeScript(colorScheme, dark)
    val latestScript = rememberUpdatedState(themeScript)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Learn Prism", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "Offline tutorial",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        Surface(
            modifier = Modifier.fillMaxSize().padding(padding),
            color = MaterialTheme.colorScheme.surface
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        setBackgroundColor(colorScheme.surface.toArgb())
                        settings.apply {
                            // Only the inline theme hook runs; the page has no
                            // scripts of its own and no storage or network use.
                            javaScriptEnabled = true
                            domStorageEnabled = false
                            allowFileAccess = false
                            allowContentAccess = false
                            blockNetworkLoads = true
                            blockNetworkImage = true
                            loadsImagesAutomatically = true
                            setSupportZoom(false)
                            builtInZoomControls = false
                            displayZoomControls = false
                            mediaPlaybackRequiresUserGesture = true
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: WebResourceRequest
                            ): Boolean = handleUrl(ctx, request.url?.toString().orEmpty())

                            @Deprecated("Deprecated in Java")
                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                url: String
                            ): Boolean = handleUrl(ctx, url)

                            override fun onPageFinished(view: WebView, url: String) {
                                view.evaluateJavascript(latestScript.value, null)
                            }
                        }
                        loadUrl("${LOCAL_URL_PREFIX}learn.html")
                    }
                },
                update = { view ->
                    view.setBackgroundColor(colorScheme.surface.toArgb())
                    view.evaluateJavascript(themeScript, null)
                },
                onRelease = { view -> view.destroy() }
            )
        }
    }
}

/** Keeps the tutorial inside the app; anything else goes to the browser. */
private fun handleUrl(context: Context, url: String): Boolean {
    if (url.startsWith(LOCAL_URL_PREFIX)) return false
    when (Uri.parse(url).scheme?.lowercase()) {
        "http", "https", "mailto" -> {
            try {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: ActivityNotFoundException) {
                // No browser installed; stay on the tutorial.
            }
        }
        // Block anything that is not a local asset or a safe external link.
    }
    return true
}

private fun hex(color: Color): String = String.format("#%06X", color.toArgb() and 0xFFFFFF)

private fun buildThemeScript(
    scheme: androidx.compose.material3.ColorScheme,
    dark: Boolean
): String {
    val tokens = linkedMapOf(
        "--bg" to scheme.background,
        "--on-bg" to scheme.onBackground,
        "--surface" to scheme.surface,
        "--on-surface" to scheme.onSurface,
        "--surface-variant" to scheme.surfaceVariant,
        "--on-surface-variant" to scheme.onSurfaceVariant,
        "--surface-container" to scheme.surfaceContainer,
        "--surface-container-high" to scheme.surfaceContainerHigh,
        "--primary" to scheme.primary,
        "--on-primary" to scheme.onPrimary,
        "--primary-container" to scheme.primaryContainer,
        "--on-primary-container" to scheme.onPrimaryContainer,
        "--secondary" to scheme.secondary,
        "--on-secondary" to scheme.onSecondary,
        "--secondary-container" to scheme.secondaryContainer,
        "--on-secondary-container" to scheme.onSecondaryContainer,
        "--tertiary" to scheme.tertiary,
        "--on-tertiary" to scheme.onTertiary,
        "--tertiary-container" to scheme.tertiaryContainer,
        "--on-tertiary-container" to scheme.onTertiaryContainer,
        "--error" to scheme.error,
        "--on-error" to scheme.onError,
        "--error-container" to scheme.errorContainer,
        "--on-error-container" to scheme.onErrorContainer,
        "--outline" to scheme.outline,
        "--outline-variant" to scheme.outlineVariant
    )
    val pairs = tokens.entries.joinToString(",") { (name, color) ->
        "'$name':'${hex(color)}'"
    }
    val theme = if (dark) "dark" else "light"
    return "(function(){if(window.prismSetTheme)window.prismSetTheme({$pairs},'$theme');})()"
}
