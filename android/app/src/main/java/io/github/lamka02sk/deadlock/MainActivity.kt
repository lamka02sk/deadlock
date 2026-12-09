package io.github.lamka02sk.deadlock

import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import io.github.lamka02sk.deadlock.app.App
import io.github.lamka02sk.deadlock.app.AppViewModel
import io.github.lamka02sk.deadlock.app.Chord
import io.github.lamka02sk.deadlock.app.ThemeMode
import io.github.lamka02sk.deadlock.ui.screens.LockScreen
import io.github.lamka02sk.deadlock.ui.theme.DeadlockTheme

/** A FragmentActivity because BiometricPrompt needs one. */
class MainActivity : FragmentActivity() {
    private val vm by lazy { ViewModelProvider(this)[AppViewModel::class.java] }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val dark = when (vm.settings.theme) {
                ThemeMode.System -> isSystemInDarkTheme()
                ThemeMode.Light -> false
                ThemeMode.Dark -> true
            }
            // Status and navigation bar icons follow the app's theme, not only the system's.
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(style, style)
            }
            // With the lock on: no screenshots, and a blank card in recents.
            LaunchedEffect(vm.settings.lock) {
                if (vm.settings.lock) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
            DeadlockTheme(dark) {
                // Nothing of the app is composed while locked.
                if (vm.showLock) {
                    LaunchedEffect(Unit) { unlock() }
                    LockScreen(vm.lockError, ::unlock)
                } else App(vm)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.canLock = BiometricManager.from(this).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS
        vm.cameBack()
    }

    override fun onStop() {
        super.onStop()
        vm.wentAway()
    }

    private fun unlock() {
        val prompt = BiometricPrompt(
            this, ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = vm.unlocked()

                override fun onAuthenticationError(code: Int, message: CharSequence) {
                    // Dismissed by the user: the Unlock button asks again, with nothing to say.
                    if (code != BiometricPrompt.ERROR_USER_CANCELED && code != BiometricPrompt.ERROR_CANCELED) vm.lockFailed(message.toString())
                }
            },
        )
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(getString(R.string.lock_prompt_title))
                .setAllowedAuthenticators(AUTHENTICATORS)
                .build(),
        )
    }

    /** Hardware keyboard shortcuts, before any field sees the key; not while locked. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !vm.showLock &&
            vm.key(Chord(event.keyCode, event.isCtrlPressed, event.isAltPressed, event.isShiftPressed))
        ) return true
        return super.dispatchKeyEvent(event)
    }

    private companion object {
        // A fingerprint (or face) or the screen lock's PIN, pattern or password; this pair works from API 26.
        const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
    }
}
