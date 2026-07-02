package com.example.virtualcheckin.ui.settings

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                colors = TopAppBarDefaults.topAppBarColors(
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        },
        modifier = modifier
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // ---- 开发者选项入口 ----
            SectionCard(title = "开发者选项") {
                Text(
                    text = "模拟定位需要先在系统开发者选项中开启「允许模拟位置」。点击下方按钮可直接进入开发者选项页面。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        Icons.Default.Build,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("打开开发者选项")
                }
            }

            // ---- 使用说明 ----
            SectionCard(title = "使用说明") {
                Text(
                    text = "不同品牌手机进入开发者选项的方式略有差异，请根据你的手机品牌查看对应步骤：",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))

                BrandGuideItem(
                    brand = "通用安卓（原生 / Pixel / 摩托罗拉等）",
                    steps = listOf(
                        "进入「设置」→「关于手机」",
                        "找到「版本号」（或「软件信息」中的「版本号」）",
                        "连续点击「版本号」7 次",
                        "提示「您现在处于开发者模式」后返回",
                        "在「设置」→「系统」中即可看到「开发者选项」"
                    )
                )

                BrandGuideItem(
                    brand = "小米 / Redmi（MIUI / HyperOS）",
                    steps = listOf(
                        "进入「设置」→「我的设备」→「全部参数与信息」",
                        "找到「MIUI 版本」或「OS 版本」",
                        "连续点击 7 次，提示「已开启开发者选项」",
                        "返回「设置」→「更多设置」→「开发者选项」"
                    )
                )

                BrandGuideItem(
                    brand = "华为 / 荣耀（EMUI / MagicOS）",
                    steps = listOf(
                        "进入「设置」→「关于手机」",
                        "连续点击「版本号」7 次",
                        "提示“您正处于开发者模式”后返回",
                        "在「设置」→「系统和更新」中找到「开发人员选项」"
                    )
                )

                BrandGuideItem(
                    brand = "OPPO / 一加（ColorOS）",
                    steps = listOf(
                        "进入「设置」→「关于本机」→「版本信息」",
                        "连续点击「版本号」7 次",
                        "提示“您已处于开发者模式”后返回",
                        "在「设置」→「其他设置」→「开发者选项」中开启"
                    )
                )

                BrandGuideItem(
                    brand = "vivo / iQOO（OriginOS / Funtouch OS）",
                    steps = listOf(
                        "进入「设置」→「系统管理」→「关于手机」",
                        "连续点击「软件版本号」7 次",
                        "提示“您已处于开发者模式”后返回",
                        "在「设置」→「系统管理」→「开发者选项」中开启"
                    )
                )

                BrandGuideItem(
                    brand = "三星（One UI）",
                    steps = listOf(
                        "进入「设置」→「关于手机」→「软件信息」",
                        "连续点击「编译编号」7 次",
                        "提示“开发者模式已启用”后返回",
                        "在「设置」→「开发者选项」中开启"
                    )
                )

                Spacer(Modifier.height(4.dp))
                HorizontalDivider()
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "开启开发者选项后，在列表中找到「选择模拟位置信息应用」（部分系统为「模拟位置应用」），选择本应用即可。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun BrandGuideItem(
    brand: String,
    steps: List<String>
) {
    var expanded by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = brand,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium
                )
                IconButton(onClick = { expanded = !expanded }) {
                    Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (expanded) "收起" else "展开",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (expanded) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    steps.forEachIndexed { index, step ->
                        Row(
                            modifier = Modifier.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Text(
                                text = "${index + 1}.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = step,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 14.sp
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 12.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )
        }
    }
}
