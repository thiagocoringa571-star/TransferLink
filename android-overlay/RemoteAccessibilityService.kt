package com.transferlink.app
import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
/** Serviço explícito. Esta versão não coleta conteúdo nem executa comandos remotos. */
class RemoteAccessibilityService : AccessibilityService() {
 override fun onAccessibilityEvent(event: AccessibilityEvent?) { }
 override fun onInterrupt() { }
}