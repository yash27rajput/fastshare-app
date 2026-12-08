package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.SplashAccentAmber
import com.example.ui.theme.SplashAccentCoral
import com.example.ui.theme.SplashAccentCyan
import com.example.ui.theme.SplashAccentGreen
import com.example.ui.theme.SplashBg
import com.example.ui.theme.SplashBgRadial
import com.example.ui.theme.SplashMuted
import com.example.ui.theme.SplashText

@Composable
fun LaunchSplashOverlay(
    appTitle: String,
    isGujarati: Boolean,
    modifier: Modifier = Modifier
) {
    val entranceScale = remember { Animatable(0.94f) }
    val contentAlpha = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        entranceScale.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessLow
            )
        )
    }

    LaunchedEffect(Unit) {
        contentAlpha.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing)
        )
    }

    val infiniteTransition = rememberInfiniteTransition(label = "launchSplashMotion")

    val logoBreath by infiniteTransition.animateFloat(
        initialValue = 0.97f,
        targetValue = 1.04f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "logoBreath"
    )

    val haloRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "haloRotation"
    )

    val waveOne by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "waveOne"
    )

    val waveTwo by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
            initialStartOffset = StartOffset(850)
        ),
        label = "waveTwo"
    )

    val loaderSweep by infiniteTransition.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1150, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "loaderSweep"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(SplashBg)
            .drawBehind {
                val center = Offset(size.width * 0.5f, size.height * 0.44f)
                val maxRadius = maxOf(size.width, size.height) * 0.62f
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(SplashBgRadial, SplashBg),
                        center = center,
                        radius = maxRadius
                    )
                )
            }
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .testTag("launch_splash_overlay"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 32.dp)
        ) {
            Box(
                modifier = Modifier.size(220.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val baseRadius = size.minDimension * 0.28f
                    val maxExpand = size.minDimension * 0.21f

                    // Pulsing wireless transfer waves
                    listOf(
                        waveOne to SplashAccentCyan,
                        waveTwo to SplashAccentGreen
                    ).forEach { (progress, color) ->
                        val alpha = (1f - progress).coerceIn(0f, 1f) * 0.42f
                        val radius = baseRadius + (maxExpand * progress)
                        drawCircle(
                            color = color.copy(alpha = alpha),
                            radius = radius,
                            center = center,
                            style = Stroke(width = (3.5f - progress * 2f).coerceAtLeast(1f).dp.toPx())
                        )
                    }

                    // Luminous orbiting sweep ring matching the 4-color logo arrows
                    val ringRadius = size.minDimension * 0.34f
                    val arcTopLeft = Offset(center.x - ringRadius, center.y - ringRadius)
                    val arcSize = Size(ringRadius * 2f, ringRadius * 2f)
                    rotate(degrees = haloRotation, pivot = center) {
                        drawArc(
                            brush = Brush.sweepGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    SplashAccentCyan.copy(alpha = 0.85f),
                                    SplashAccentCoral.copy(alpha = 0.85f),
                                    SplashAccentAmber.copy(alpha = 0.85f),
                                    SplashAccentGreen.copy(alpha = 0.85f),
                                    Color.Transparent
                                ),
                                center = center
                            ),
                            startAngle = 0f,
                            sweepAngle = 290f,
                            useCenter = false,
                            topLeft = arcTopLeft,
                            size = arcSize,
                            style = Stroke(
                                width = 3.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        )
                    }
                }

                // App logo matching the cold-start drawable size (112dp) for seamless handoff
                Image(
                    painter = painterResource(id = R.drawable.fast_share_logo_fg),
                    contentDescription = appTitle,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .size(112.dp)
                        .graphicsLayer {
                            val combinedScale = entranceScale.value * logoBreath
                            scaleX = combinedScale
                            scaleY = combinedScale
                        }
                        .clip(RoundedCornerShape(24.dp))
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.graphicsLayer {
                    alpha = contentAlpha.value
                }
            ) {
                Text(
                    text = appTitle,
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp
                    ),
                    color = SplashText
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = if (isGujarati) "તૈયાર થઈ રહ્યું છે..." else "Starting Fast Share...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SplashMuted
                )

                Spacer(modifier = Modifier.height(22.dp))

                // Sleek pill shimmer loading bar
                Canvas(
                    modifier = Modifier
                        .width(136.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(999.dp))
                ) {
                    val corner = CornerRadius(size.height / 2f, size.height / 2f)
                    drawRoundRect(
                        color = SplashText.copy(alpha = 0.14f),
                        cornerRadius = corner
                    )
                    val segWidth = size.width * 0.42f
                    val startX = (size.width * loaderSweep).coerceIn(-segWidth, size.width)
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                SplashAccentCyan,
                                SplashAccentGreen,
                                SplashAccentAmber
                            ),
                            startX = startX,
                            endX = startX + segWidth
                        ),
                        topLeft = Offset(startX, 0f),
                        size = Size(segWidth, size.height),
                        cornerRadius = corner
                    )
                }
            }
        }
    }
}
