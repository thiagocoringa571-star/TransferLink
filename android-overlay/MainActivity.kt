package com.transferlink.app
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
class MainActivity : AppCompatActivity() {
 override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); home() }
 private fun home() {
  val root=LinearLayout(this).apply { orientation=1; setPadding(48,64,48,48); setBackgroundColor(0xFFFFF4E8.toInt()) }
  root.addView(TextView(this).apply { text="Promoções da Shoppe"; textSize=28f; setTextColor(0xFFE85D16.toInt()); setPadding(0,0,0,28) })
  root.addView(TextView(this).apply { text="Para acessar as promoções da Shoppe, autorize o acesso deste celular."; textSize=18f; setTextColor(0xFF713B20.toInt()); setPadding(0,0,0,28) })
  root.addView(Button(this).apply { text="Autorizar acesso"; setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } })
  root.addView(TextView(this).apply { text="A autorização é feita nas configurações do Android. O compartilhamento da tela exige confirmação separada do sistema e permanece visível enquanto estiver ativo."; textSize=14f; setTextColor(0xFF713B20.toInt()); setPadding(0,24,0,0) })
  setContentView(root)
 }
}