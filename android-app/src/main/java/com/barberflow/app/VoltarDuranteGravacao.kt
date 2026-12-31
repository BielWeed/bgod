package com.barberflow.app

import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem

// Sem Android: o computador compila este mesmo arquivo.

internal fun isBackBlocked(busy: Boolean, destination: Destination): Boolean =
    busy && (
        destination == Destination.InstalacaoItem(InstallItem.COPIA) ||
            destination is Destination.NovoAgendamento
        )

internal fun novoAgendamentoBackTarget(current: AppNavigationState): AppNavigationState? =
    if (current.destination is Destination.NovoAgendamento) current.onBack() else null
