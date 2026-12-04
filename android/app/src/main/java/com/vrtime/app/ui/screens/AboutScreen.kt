package com.vrtime.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vrtime.app.BuildConfig
import com.vrtime.app.ui.components.VRIcons
import com.vrtime.app.ui.theme.VRColors

@Composable
fun AboutScreen(
    onMessage: (String, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val repoUrl = BuildConfig.GITHUB_REPO_URL

    fun openGitHub() {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(repoUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            onMessage("未找到可打开网页的浏览器，请复制项目地址在外部打开", true)
        }
    }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Brand & Version Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = VRColors.Surface,
            border = BorderStroke(1.dp, VRColors.Border)
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(Color(0xFF16202F))
                            .border(1.dp, Color(0xFF2B374C), RoundedCornerShape(13.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = VRIcons.Headset,
                            contentDescription = "VR Time",
                            tint = VRColors.Emerald,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "VR Time",
                                fontSize = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = VRColors.TextPrimary
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(VRColors.EmeraldDimBg)
                                    .border(1.dp, VRColors.EmeraldDimBorder, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "v${BuildConfig.VERSION_NAME}",
                                    fontSize = 11.sp,
                                    color = VRColors.Emerald
                                )
                            }
                        }
                        Text(
                            text = "面向 Meta Quest 与 PICO 的开源 VR 游玩时长记录工具",
                            fontSize = 13.sp,
                            color = VRColors.TextSecondary
                        )
                    }
                }

                HorizontalDivider(color = VRColors.Border)

                Text(
                    text = "自动统计每日 VR 游玩时长、单款应用累计时长与 PCVR 串流时长（支持 Virtual Desktop、Steam Link、Meta Air Link、PICO 互联与 ALVR），以 GitHub 风格热力图直观回顾你的每一次沉浸时光，支持多头显云端同步与一键本地导出备份。",
                    fontSize = 13.sp,
                    color = VRColors.TextSecondary,
                    lineHeight = 21.sp
                )
            }
        }

        // GitHub Open Source Repository Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = VRColors.Surface,
            border = BorderStroke(1.dp, VRColors.Border)
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "GitHub 开源项目",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = VRColors.TextPrimary
                )
                Text(
                    text = "欢迎访问项目主页查看源码、提交建议或获取最新安装包（MIT 开源协议）。",
                    fontSize = 12.sp,
                    color = VRColors.TextSecondary
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(9.dp))
                        .background(VRColors.Background)
                        .border(1.dp, VRColors.Border, RoundedCornerShape(9.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = repoUrl,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        color = VRColors.QuestBlue
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = ::openGitHub,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = VRColors.EmeraldAction),
                        modifier = Modifier.heightIn(min = 46.dp)
                    ) {
                        Icon(
                            imageVector = VRIcons.ExternalLink,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("跳转到 GitHub 项目地址", fontSize = 13.sp, color = Color.White)
                    }
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("github_url", repoUrl))
                            onMessage("已复制 GitHub 项目地址", false)
                        },
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        border = BorderStroke(1.dp, VRColors.Border),
                        modifier = Modifier.heightIn(min = 46.dp)
                    ) {
                        Text("复制地址", fontSize = 13.sp, color = VRColors.TextPrimary)
                    }
                }
            }
        }
    }
}
