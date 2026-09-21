package com.wonder.remote

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wonder.remote.service.RemoteControlService
import com.wonder.remote.service.TouchAccessibilityService
import kotlinx.coroutines.delay
import kotlin.random.Random

class MainActivity : ComponentActivity() {

    private lateinit var projectionManager: MediaProjectionManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        setContent {
            WonderCastTheme {
                MainScreen(
                    onOpenAccessibilitySettings = { openAccessibilitySettings() },
                    onRequestMediaProjection = { launcher ->
                        launcher.launch(projectionManager.createScreenCaptureIntent())
                    },
                    onStartStreaming = { pin, serverUrl, resultCode, data ->
                        RemoteControlService.mediaProjectionPermissionResultData = data

                        val serviceIntent = Intent(this, RemoteControlService::class.java).apply {
                            action = RemoteControlService.ACTION_START
                            putExtra(RemoteControlService.EXTRA_PIN, pin)
                            putExtra(RemoteControlService.EXTRA_SERVER_URL, serverUrl)
                        }
                        startForegroundService(serviceIntent)
                    },
                    onStopStreaming = {
                        val serviceIntent = Intent(this, RemoteControlService::class.java).apply {
                            action = RemoteControlService.ACTION_STOP
                        }
                        startService(serviceIntent)
                    }
                )
            }
        }
    }

    private fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        startActivity(intent)
    }
}

@Composable
fun MainScreen(
    onOpenAccessibilitySettings: () -> Unit,
    onRequestMediaProjection: (androidx.activity.result.ActivityResultLauncher<Intent>) -> Unit,
    onStartStreaming: (pin: String, serverUrl: String, resultCode: Int, data: Intent) -> Unit,
    onStopStreaming: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("wondercast_prefs", Context.MODE_PRIVATE) }

    var pin by remember { mutableStateOf(generateRandomPin()) }
    var secondsRemaining by remember { mutableStateOf(180) }
    var isStreaming by remember { mutableStateOf(false) }
    val defaultCloudUrl = "wss://wondercast.onrender.com"
    var serverUrl by remember { 
        val saved = prefs.getString("saved_server_url", null)
        val initialUrl = if (saved.isNullOrBlank() || saved.contains("172.30.") || saved.contains("127.0.0.1") || saved.contains("10.0.2.2")) {
            defaultCloudUrl
        } else {
            saved
        }
        mutableStateOf(initialUrl) 
    }
    var isAccessibilityActive by remember { mutableStateOf(false) }

    // Check accessibility status
    LaunchedEffect(Unit) {
        while (true) {
            isAccessibilityActive = TouchAccessibilityService.instance != null
            delay(1000)
        }
    }

    // 3-Minute PIN countdown timer (Problem 6)
    LaunchedEffect(pin) {
        secondsRemaining = 180
        while (secondsRemaining > 0) {
            delay(1000)
            secondsRemaining--
        }
        if (!isStreaming) {
            pin = generateRandomPin()
        }
    }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            isStreaming = true
            val cleanUrl = serverUrl.trim().replace("\r", "").replace("\n", "").trimEnd('/')
            prefs.edit().putString("saved_server_url", cleanUrl).apply()
            onStartStreaming(pin, cleanUrl, result.resultCode, result.data!!)
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(0xFF0B0F19)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Header
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Image(
                    painter = painterResource(id = R.drawable.app_logo),
                    contentDescription = "WonderCast Logo",
                    modifier = Modifier
                        .size(68.dp)
                        .clip(RoundedCornerShape(18.dp))
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "WonderCast",
                    color = Color.White,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Secure Remote Mobile Access",
                    color = Color(0xFF94A3B8),
                    fontSize = 13.sp
                )
            }

            // PIN Display Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF131B2E))
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "YOUR 6-DIGIT ACCESS PIN",
                        color = Color(0xFF64748B),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = "${pin.substring(0, 3)} - ${pin.substring(3)}",
                        color = Color(0xFF6366F1),
                        fontSize = 38.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = FontFamily.Monospace
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = "Expires in ${secondsRemaining / 60}:${(secondsRemaining % 60).toString().padStart(2, '0')}",
                        color = if (secondsRemaining < 30) Color(0xFFEF4444) else Color(0xFF94A3B8),
                        fontSize = 12.sp
                    )
                }
            }

            // Permission Checklist
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Accessibility Service Card
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isAccessibilityActive) Color(0x1510B981) else Color(0x15EF4444)
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text(
                                text = "Touch Accessibility",
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp
                            )
                            Text(
                                text = if (isAccessibilityActive) "Enabled & Ready" else "Requires Permission",
                                color = if (isAccessibilityActive) Color(0xFF10B981) else Color(0xFFEF4444),
                                fontSize = 12.sp
                            )
                        }

                        if (!isAccessibilityActive) {
                            Button(
                                onClick = onOpenAccessibilitySettings,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6366F1))
                            ) {
                                Text("Enable", fontSize = 12.sp)
                            }
                        }
                    }
                }

                // Server URL input for local Wi-Fi / USB testing
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it.replace("\r", "").replace("\n", "").trim() },
                    label = { Text("Signaling Hub URL", color = Color(0xFF94A3B8), fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color(0xFF6366F1),
                        unfocusedBorderColor = Color(0xFF334155)
                    )
                )
            }

            // Action Buttons
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!isStreaming) {
                    Button(
                        onClick = { onRequestMediaProjection(mediaProjectionLauncher) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                        enabled = isAccessibilityActive,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6366F1))
                    ) {
                        Text("Start WonderCast Session", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Button(
                        onClick = {
                            isStreaming = false
                            onStopStreaming()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444))
                    ) {
                        Text("Stop Remote Access", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

fun generateRandomPin(): String {
    return Random.nextInt(100000, 999999).toString()
}

@Composable
fun WonderCastTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF6366F1),
            secondary = Color(0xFF8B5CF6),
            background = Color(0xFF0B0F19),
            surface = Color(0xFF131B2E)
        ),
        content = content
    )
}
