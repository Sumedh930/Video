package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.diagnostics.BideoDiagnostics
import com.example.ui.ReelCraftViewModel
import com.example.ui.screens.StudioScreen
import com.example.ui.theme.BideoTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BideoDiagnostics.install(this)
        configureAppCheck(this, intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        setContent {
            BideoTheme {
                BideoApp()
            }
        }
    }
}

@Composable
fun BideoApp(
    viewModel: ReelCraftViewModel = viewModel(),
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var askedNotificationPermission by remember { mutableStateOf(false) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        // Generation continues seamlessly whether granted or denied
    }

    fun requestBackgroundNotificationIfNeeded() {
        if (askedNotificationPermission) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                askedNotificationPermission = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.snackbarEvents.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        StudioScreen(
            uiState = uiState,
            onModeSelect = viewModel::selectMode,
            onTextChange = viewModel::updateActiveText,
            onQuickIdeaSelect = viewModel::applyQuickIdea,
            onClearText = viewModel::clearActiveText,
            onMagicAssistClick = viewModel::runMagicAssist,
            onLanguageSelect = viewModel::selectLanguage,
            onAspectRatioSelect = viewModel::selectAspectRatio,
            onStyleSelect = viewModel::selectStyle,
            onSceneAnimationSelect = viewModel::selectSceneAnimation,
            onCaptionStyleSelect = viewModel::selectCaptionStyle,
            onCaptionPositionSelect = viewModel::selectCaptionPosition,
            onTextFontStyleSelect = viewModel::selectTextFontStyle,
            onVoicePersonaSelect = viewModel::selectVoicePersona,
            onVoiceEngineModeSelect = viewModel::selectVoiceEngineMode,
            onVoiceEmotionSelect = viewModel::selectVoiceEmotion,
            onVoicePreviewToggle = viewModel::toggleVoicePreview,
            onDownloadOfflineVoicePack = viewModel::downloadOfflineVoicePack,
            onCancelOfflineVoicePackDownload = viewModel::cancelOfflineVoicePackDownload,
            onRemoveOfflineVoicePack = viewModel::removeOfflineVoicePack,
            onBackgroundMusicSelect = viewModel::selectBackgroundMusic,
            onToggleBackgroundMusic = viewModel::toggleBackgroundMusic,
            onMusicVolumeChange = viewModel::setMusicVolume,
            onSfxEnabledChange = viewModel::setSfxEnabled,
            onSfxVolumeChange = viewModel::setSfxVolume,
            onToggleSfx = viewModel::toggleSfxEnabled,
            onToggleCaptions = viewModel::toggleCaptions,
            onVoicePaceSelect = viewModel::selectVoicePace,
            onVideoLengthSelect = viewModel::selectVideoLength,
            onExportQualitySelect = viewModel::selectExportQuality,
            onHookTitleEnabledChange = viewModel::setHookTitleEnabled,
            onProgressBarEnabledChange = viewModel::setProgressBarEnabled,
            onWatermarkTextChange = viewModel::updateWatermarkText,
            onInstantReeditClick = viewModel::instantReeditCurrentVideo,
            onGenerateClick = {
                requestBackgroundNotificationIfNeeded()
                viewModel.generateVideo()
            },
            onPreviewStoryboardClick = viewModel::previewStoryboard,
            onSceneNarrationChange = viewModel::updateSceneNarration,
            onSceneVisualChange = viewModel::updateSceneVisual,
            onMoveScene = viewModel::moveScene,
            onRemoveScene = viewModel::removeScene,
            onAddScene = viewModel::addBlankScene,
            onRenderStoryboardClick = {
                requestBackgroundNotificationIfNeeded()
                viewModel.renderStoryboard()
            },
            onEditCompletedScenes = viewModel::editCompletedVideoScenes,
            onOpenRecentVideo = viewModel::openRecentVideo,
            onDeleteRecentVideo = viewModel::deleteRecentVideo,
            onResetState = viewModel::resetState,
            onCancelGeneration = viewModel::cancelGeneration,
            onSaveVideo = viewModel::saveVideoToGallery,
            onSubmitFeedback = viewModel::submitVideoFeedback,
            onReportContent = viewModel::reportOffensiveContent,
            onNotifyMessage = viewModel::notifyMessage,
            modifier = Modifier.padding(innerPadding),
        )
    }
}
