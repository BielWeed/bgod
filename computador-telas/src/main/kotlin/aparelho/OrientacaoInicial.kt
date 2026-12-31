package com.barberflow.app

/** O estado do robô que a orientação inicial confere. No computador ele nunca está pronto: ainda não há como ligar. */
internal class OnboardingRuntimeStatus {
    val robotReady: Boolean get() = false
}
