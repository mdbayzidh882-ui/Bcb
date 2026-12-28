package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.ui.theme.MyApplicationTheme

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val darkBar = SystemBarStyle.dark(Color.parseColor("#0B0C14"))
    enableEdgeToEdge(statusBarStyle = darkBar, navigationBarStyle = darkBar)
    setContent {
      MyApplicationTheme {
        AutoCaptionScreen()
      }
    }
  }
}
