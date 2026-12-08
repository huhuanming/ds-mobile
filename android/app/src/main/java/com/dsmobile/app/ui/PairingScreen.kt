package com.dsmobile.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsmobile.app.model.DSColors

@Composable
fun PairingScreen(
    onPair: (uri: String, customRelay: String?) -> Unit,
) {
    var manualURI by remember { mutableStateOf("") }
    var customRelayURL by remember { mutableStateOf("") }
    var showScanner by rememberSaveable { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    fun submit(uri: String) {
        errorMsg = null
        try {
            onPair(uri, customRelayURL.takeIf { it.isNotBlank() })
        } catch (e: Exception) {
            errorMsg = e.message ?: "配对失败"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Brush.linearGradient(listOf(DSColors.Accent, Color(0xFF6A84FF)))),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Shield, contentDescription = null, tint = Color.White, modifier = Modifier.size(36.dp))
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("DS Mobile", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                "零信任端到端加密 · 直连你的本机 DSH & DS Bot",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SecurityRow(Icons.Filled.Key, "Noise_IK 端到端加密，私钥锁在 Android Keystore")
                SecurityRow(Icons.Filled.Lock, "自建本机 Relay + Cloudflare Tunnel，零第三方云")
                SecurityRow(Icons.Filled.VerifiedUser, "中继仅转发密文，被攻破也无法控机或窃密")
            }
        }

        Button(
            onClick = { showScanner = true },
            colors = ButtonDefaults.buttonColors(containerColor = DSColors.Accent),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) {
            Icon(Icons.Filled.QrCodeScanner, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("扫描电脑端 DS Bot 配对二维码", fontWeight = FontWeight.SemiBold)
        }

        Card(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("或手动粘贴配对链接", style = MaterialTheme.typography.titleSmall)

                OutlinedTextField(
                    value = manualURI,
                    onValueChange = { manualURI = it },
                    placeholder = { Text("dsbot://pair?v=1&server=...", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 3,
                )

                OutlinedTextField(
                    value = customRelayURL,
                    onValueChange = { customRelayURL = it },
                    placeholder = { Text("可选：覆盖 Relay (如 wss://ds.yourdomain.com/v1/link)", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (errorMsg != null) {
                    Text(errorMsg!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }

                OutlinedButton(
                    onClick = { submit(manualURI) },
                    enabled = manualURI.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("连接并配对")
                }
            }
        }

        Text(
            "在电脑端 DeepSeek Harness → Settings → Connect → Phone 中开启手机访问并生成二维码",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        ExportDiagnosticsButton()
        ApkUpdateCard()
    }

    if (showScanner) {
        QRScannerDialog(
            onScanned = { code ->
                showScanner = false
                manualURI = code
                submit(code)
            },
            onDismiss = { showScanner = false },
        )
    }
}

@Composable
private fun SecurityRow(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, contentDescription = null, tint = DSColors.Accent, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
